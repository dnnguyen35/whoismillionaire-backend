package com.whoisthegambleking.backend.migration;

import com.github.f4b6a3.uuid.UuidCreator;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exit CHECKs, nullable receipt FKs, request namespace and populated V17 preservation need isolated SQL. */
class GameExitMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-08T04:00:00.123456Z");
    private final UUID timedGame = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID untimedGame = id();
    private final UUID releasedGame = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:game-exit-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("18").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("15").load().migrate();
        seedLegacy();
        jdbc.update("UPDATE game_rule_sets SET inactivity_seconds=137");
        for (UUID game : List.of(timedGame, untimedGame)) {
            activate(game, !game.equals(untimedGame));
            UUID answer = answer(game, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
            receipt(game, id(), answer, "A", "BETWEEN_QUESTIONS");
            jdbc.update("UPDATE game_sessions SET phase='BETWEEN_QUESTIONS',score=300,guaranteed_score=100,last_answered_at=? WHERE id=?",
                    NOW.plusSeconds(20), game);
        }
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,recorded_at)
                VALUES (?,?,?,'OPEN_QUESTION',1,'PRESENTING',?,?,?)
                """, id(), timedGame, id(), NOW, NOW.plusSeconds(10), NOW);
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at)
                VALUES (?,?,?,'START_ANSWERING',1,'QUESTION_ACTIVE',?,?,?,?,?)
                """, id(), timedGame, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(10), NOW.plusSeconds(40), NOW.plusSeconds(10));
        for (String state : List.of("CREATED", "PRESENTING", "QUESTION_ACTIVE", "UNTIMED_ACTIVE", "WON", "LOST", "LEGACY_TIMEOUT")) {
            additionalLegacyState(state);
        }
        Flyway.configure().configuration(flyway.getConfiguration()).target("17").load().migrate();
        if (!test.getTags().contains("upgradeV17")) flyway.migrate();
    }

    @AfterEach void dispose() throws Exception { if (connection != null) connection.close(); }

    private void activate(UUID game, boolean timed) {
        jdbc.update("""
                UPDATE game_sessions SET phase='QUESTION_ACTIVE',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=? WHERE id=?
                """, NOW, NOW.plusSeconds(10), NOW.plusSeconds(10), timed ? NOW.plusSeconds(40) : null, game);
    }

    private void seedLegacy() {
        UUID first = id(); UUID second = id(); UUID rule = id();
        jdbc.update("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'First player',?,?)", first, NOW, NOW);
        jdbc.update("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Second player',?,?)", second, NOW, NOW);
        jdbc.update("""
                INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                    timed_allowed,untimed_allowed,default_timer_enabled,created_at)
                VALUES (?,2,10,86400,TRUE,TRUE,TRUE,?)
                """, rule, NOW);
        for (int tier = 1; tier <= 3; tier++) jdbc.update(
                "INSERT INTO game_rule_tiers(id,rule_set_id,tier,question_count,answer_seconds) VALUES (?,?,?,?,30)",
                id(), rule, tier, tier == 1 ? 2 : 0);
        for (int number = 1; number <= 2; number++) jdbc.update(
                "INSERT INTO game_rule_levels(id,rule_set_id,question_number,score,guaranteed) VALUES (?,?,?,?,FALSE)",
                id(), rule, number, number * 100L);
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=1 WHERE mode='CHALLENGE'", rule, NOW);
        jdbc.update("INSERT INTO categories(id,code) VALUES (1,'FIXTURE')");
        jdbc.update("INSERT INTO subcategories(id,category_id,code) VALUES (1,1,'FIXTURE')");
        for (UUID game : List.of(timedGame, untimedGame, releasedGame)) {
            UUID owner = game.equals(untimedGame) ? second : first;
            jdbc.update("""
                    INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,active_player_id,created_at,revision)
                    VALUES (?,?,?,'CHALLENGE',?,?,?,?,3)
                    """, game, owner, rule, !game.equals(untimedGame), id(), game.equals(releasedGame) ? null : owner, NOW);
        }
        for (int number = 1; number <= 2; number++) {
            jdbc.update("INSERT INTO questions(id,source_id,status,current_version,created_at,updated_at) VALUES (?,?,'ACTIVE',1,?,?)",
                    number, "FIXTURE_" + number, NOW, NOW);
            UUID version = id();
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,1,1,1,'VN','Fixture question','A','B','C','D','A','Fixture explanation',?,?,?)
                    """, version, number, "fixture_" + number, "a".repeat(64), NOW);
            for (UUID game : List.of(timedGame, untimedGame, releasedGame)) jdbc.update(
                    "INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,?,?,?)",
                    id(), game, number, number, version);
        }
    }

    private UUID answer(UUID game, int number, String selected, String outcome, boolean won,
                        OffsetDateTime answeredAt) {
        boolean timed = !game.equals(untimedGame);
        UUID answer = id();
        jdbc.update("""
                INSERT INTO game_answers(id,session_id,question_number,selected_option,correct_option,outcome,
                    timer_enabled,answer_started_at,expires_at,answered_at,score,guaranteed_score,phase,won)
                VALUES (?,?,?,?,'A',?,?,?,?,?,?,?,?,?)
                """, answer, game, number, selected, outcome, timed, NOW.plusSeconds(10),
                timed ? NOW.plusSeconds(40) : null, answeredAt,
                outcome.equals("CORRECT") ? (won ? 200L : 100L) : 0L, 0L,
                won || !outcome.equals("CORRECT") ? "FINISHED" : "BETWEEN_QUESTIONS", won);
        return answer;
    }

    private void receipt(UUID game, UUID request, UUID answer, String selected, String phase) {
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,
                    phase,presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,
                    selected_option,answer_id)
                VALUES (?,?,?,'SUBMIT_ANSWER',1,?,?,?,?,?,?,?,?)
                """, id(), game, request, phase, NOW, NOW.plusSeconds(10), NOW.plusSeconds(10),
                game.equals(untimedGame) ? null : NOW.plusSeconds(40), NOW.plusSeconds(20), selected, answer);
    }

    private void additionalLegacyState(String state) {
        UUID owner = id(); UUID game = id();
        boolean timed = !state.equals("UNTIMED_ACTIVE");
        jdbc.update("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Legacy fixture',?,?)", owner, NOW, NOW);
        jdbc.update("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,active_player_id,created_at)
                SELECT ?,?,rule_set_id,mode,?,?,?,created_at FROM game_sessions WHERE id=?
                """, game, owner, timed, id(), owner, timedGame);
        var questions = jdbc.queryForList("SELECT * FROM game_session_questions WHERE session_id=? ORDER BY question_number", timedGame);
        for (var question : questions) jdbc.update("""
                INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,?,?,?)
                """, id(), game, question.get("QUESTION_NUMBER"), question.get("QUESTION_ID"), question.get("QUESTION_VERSION_ID"));
        if (state.equals("CREATED")) return;
        if (state.equals("PRESENTING")) {
            jdbc.update("UPDATE game_sessions SET phase='PRESENTING',current_question_number=1,presented_at=?,presentation_expires_at=? WHERE id=?",
                    NOW, NOW.plusSeconds(10), game);
            return;
        }
        activate(game, timed);
        if (state.equals("QUESTION_ACTIVE") || state.equals("UNTIMED_ACTIVE")) return;
        boolean won = state.equals("WON");
        boolean timeout = state.equals("LEGACY_TIMEOUT");
        var answeredAt = NOW.plusSeconds(timeout ? 50 : 20);
        answer(game, won ? 2 : 1, timeout ? null : won ? "A" : "B", won ? "CORRECT" : timeout ? "TIMEOUT" : "WRONG", won, answeredAt);
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',active_player_id=NULL,current_question_number=?,score=?,
                    last_answered_at=?,result=?,finished_at=? WHERE id=?
                """, won ? 2 : 1, won ? 200L : 0L, answeredAt, won ? "WON" : "LOST", answeredAt, game);
    }

    private void inactive(UUID game) {
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',active_player_id=NULL,result='INACTIVITY',
                    score=guaranteed_score,finished_at=inactivity_expires_at WHERE id=?
                """, game);
    }

    private void exit(UUID game, String action, OffsetDateTime at) {
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',active_player_id=NULL,result=?,finished_at=?,
                    score=CASE WHEN ?='ABANDON' THEN guaranteed_score ELSE score END WHERE id=?
                """, action.equals("STOP") ? "STOPPED" : "ABANDONED", at, action, game);
    }

    private void exitReceipt(UUID game, UUID request, String action, String from) {
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,
                    phase,presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,
                    exit_from_phase,timer_enabled,score,guaranteed_score,last_answered_at,inactivity_expires_at,result,finished_at)
                SELECT ?,id,?,?,current_question_number,phase,presented_at,presentation_expires_at,answer_started_at,
                    expires_at,finished_at,?,timer_enabled,score,guaranteed_score,last_answered_at,
                    inactivity_expires_at,result,finished_at FROM game_sessions WHERE id=?
                """, id(), request, action, from, game);
    }

    private void prepare(UUID game, String phase) {
        boolean timed = game.equals(timedGame);
        if (phase.equals("BETWEEN_QUESTIONS")) return;
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", game);
        jdbc.update("DELETE FROM game_answers WHERE session_id=?", game);
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                    presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                    last_answered_at=NULL,inactivity_expires_at=NULL WHERE id=?
                """, game);
        if (phase.equals("CREATED")) return;
        jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',current_question_number=1,presented_at=?,
                    presentation_expires_at=? WHERE id=?
                """, NOW, NOW.plusSeconds(10), game);
        if (phase.equals("QUESTION_ACTIVE")) activate(game, timed);
    }

    @Test @Tag("fresh") void freshSchemaHasNullablePreQuestionSnapshotAndNoGameplaySeed() throws Exception {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("18");
        for (String table : List.of("game_sessions", "game_session_questions", "game_answers", "game_presentation_commands", "game_rule_sets")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        for (String column : List.of("QUESTION_NUMBER", "PRESENTED_AT", "PRESENTATION_EXPIRES_AT")) {
            try (var rows = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_PRESENTATION_COMMANDS", column)) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getInt("NULLABLE")).isEqualTo(1);
            }
        }
        for (String column : List.of("FINISHED_AT", "LAST_ANSWERED_AT", "INACTIVITY_EXPIRES_AT")) {
            try (var rows = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_PRESENTATION_COMMANDS", column)) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
            }
        }
        flyway.validate();
    }

    @Test @Tag("upgradeV17") void populatedUpgradePreservesEveryOldValueUuidReceiptAndChecksumAndIsRepeatable() throws Exception {
        inactive(untimedGame);
        var before = snapshot();
        var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = snapshot();
        after.get("GAME_PRESENTATION_COMMANDS").forEach(row -> {
            for (String column : List.of("EXIT_FROM_PHASE", "TIMER_ENABLED", "SCORE", "GUARANTEED_SCORE",
                    "LAST_ANSWERED_AT", "INACTIVITY_EXPIRES_AT", "RESULT", "FINISHED_AT")) {
                assertThat(row.remove(column)).isNull();
            }
        });
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .hasSize(history.size() + 1).containsAll(history);
        assertThat(jdbc.queryForObject("SELECT id FROM game_sessions WHERE id=?", UUID.class, timedGame).version()).isEqualTo(4);
        var migrated = snapshot();
        var migratedHistory = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(snapshot()).isEqualTo(migrated);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .isEqualTo(migratedHistory);
        flyway.validate();
    }

    @ParameterizedTest @CsvSource({"CREATED,true", "CREATED,false", "PRESENTING,true", "PRESENTING,false",
            "QUESTION_ACTIVE,true", "QUESTION_ACTIVE,false", "BETWEEN_QUESTIONS,true", "BETWEEN_QUESTIONS,false"})
    void abandonmentPersistsEveryApprovedPhaseAndTimingShapeWithoutFakeAnswers(String phase, boolean timed) throws Exception {
        UUID game = timed ? timedGame : untimedGame;
        prepare(game, phase);
        var before = snapshot();
        var at = NOW.plusSeconds(phase.equals("CREATED") ? 0 : phase.equals("PRESENTING") ? 5 : 25);
        exit(game, "ABANDON", at);
        UUID request = id(); exitReceipt(game, request, "ABANDON", phase);
        var row = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", game);
        var receipt = jdbc.queryForMap("SELECT * FROM game_presentation_commands WHERE request_id=?", request);
        assertThat(row.get("RESULT")).isEqualTo("ABANDONED");
        assertThat(row.get("SCORE")).isEqualTo(phase.equals("BETWEEN_QUESTIONS") ? 100L : 0L);
        assertThat(row.get("ACTIVE_PLAYER_ID")).isNull();
        assertThat(receipt.get("EXIT_FROM_PHASE")).isEqualTo(phase);
        assertThat(receipt.get("TIMER_ENABLED")).isEqualTo(timed);
        for (String column : List.of("CURRENT_QUESTION_NUMBER", "PRESENTED_AT", "PRESENTATION_EXPIRES_AT",
                "ANSWER_STARTED_AT", "EXPIRES_AT", "LAST_ANSWERED_AT", "INACTIVITY_EXPIRES_AT")) {
            var prior = before.get("GAME_SESSIONS").stream().filter(r -> game.equals(r.get("ID"))).findFirst().orElseThrow();
            assertThat(row.get(column)).isEqualTo(prior.get(column));
            assertThat(receipt.get(column.equals("CURRENT_QUESTION_NUMBER") ? "QUESTION_NUMBER" : column)).isEqualTo(row.get(column));
        }
        assertThat(snapshot().get("GAME_ANSWERS")).isEqualTo(before.get("GAME_ANSWERS"));
        assertThat(snapshot().get("GAME_PRESENTATION_COMMANDS")).containsAll(before.get("GAME_PRESENTATION_COMMANDS"));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void stopKeepsCurrentTotalAndOriginalIdleWindowInBothModes(boolean timed) {
        UUID game = timed ? timedGame : untimedGame;
        exit(game, "STOP", NOW.plusSeconds(50)); // Old timed answer deadline has already passed.
        UUID request = id(); exitReceipt(game, request, "STOP", "BETWEEN_QUESTIONS");
        var receipt = jdbc.queryForMap("SELECT * FROM game_presentation_commands WHERE request_id=?", request);
        assertThat(receipt.get("SCORE")).isEqualTo(300L);
        assertThat(receipt.get("GUARANTEED_SCORE")).isEqualTo(100L);
        assertThat(receipt.get("RESULT")).isEqualTo("STOPPED");
        assertThat(receipt.get("LAST_ANSWERED_AT")).isEqualTo(NOW.plusSeconds(20));
        assertThat(receipt.get("INACTIVITY_EXPIRES_AT")).isEqualTo(NOW.plusSeconds(157));
    }

    @ParameterizedTest @CsvSource({"PRESENTING,true", "QUESTION_ACTIVE,true", "QUESTION_ACTIVE,false"})
    void laterQuestionAbandonmentPreservesPriorAnswerAndSavedGuarantee(String phase, boolean timed) {
        UUID game = timed ? timedGame : untimedGame;
        jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',current_question_number=2,presented_at=?,presentation_expires_at=?,
                    answer_started_at=NULL,expires_at=NULL,inactivity_expires_at=NULL WHERE id=?
                """, NOW.plusSeconds(30), NOW.plusSeconds(40), game);
        if (phase.equals("QUESTION_ACTIVE")) jdbc.update("""
                UPDATE game_sessions SET phase='QUESTION_ACTIVE',answer_started_at=?,expires_at=? WHERE id=?
                """, NOW.plusSeconds(31), timed ? NOW.plusSeconds(61) : null, game);
        exit(game, "ABANDON", NOW.plusSeconds(35));
        UUID request = id(); exitReceipt(game, request, "ABANDON", phase);
        var receipt = jdbc.queryForMap("SELECT * FROM game_presentation_commands WHERE request_id=?", request);
        assertThat(receipt.get("SCORE")).isEqualTo(100L);
        assertThat(receipt.get("LAST_ANSWERED_AT")).isEqualTo(NOW.plusSeconds(20));
    }

    @ParameterizedTest @ValueSource(strings = {"active_player_id=player_id", "result=NULL", "finished_at=NULL",
            "finished_at=created_at", "finished_at=inactivity_expires_at", "inactivity_expires_at=NULL",
            "last_answered_at=NULL", "result='UNKNOWN'"})
    void invalidStopCannotOverwriteAnyRow(String change) throws Exception {
        exit(timedGame, "STOP", NOW.plusSeconds(50)); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_sessions SET " + change + " WHERE id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @CsvSource({"CREATED,STOP,1", "PRESENTING,STOP,5", "QUESTION_ACTIVE,STOP,25",
            "PRESENTING,ABANDON,10", "QUESTION_ACTIVE,ABANDON,40", "BETWEEN_QUESTIONS,ABANDON,157"})
    void wrongStopPhaseOrExactDueAbandonmentIsRejected(String phase, String action, int seconds) throws Exception {
        prepare(timedGame, phase); var before = snapshot();
        assertThatThrownBy(() -> exit(timedGame, action, NOW.plusSeconds(seconds)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void abandonmentCannotRetainTotalAboveGuaranteeOrInventAPreAnswerPayout() throws Exception {
        exit(timedGame, "ABANDON", NOW.plusSeconds(50));
        prepare(untimedGame, "CREATED"); exit(untimedGame, "ABANDON", NOW);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_sessions SET score=300 WHERE id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE game_sessions SET score=100,guaranteed_score=100 WHERE id=?", untimedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"result=NULL", "score=NULL", "timer_enabled=NULL",
            "timer_enabled=FALSE", "exit_from_phase=NULL", "result='WON'", "action='STOP'", "score=300",
            "question_number=NULL", "answer_started_at=NULL", "finished_at=recorded_at - INTERVAL '1' SECOND",
            "selected_option='A'", "inactivity_expires_at=NULL"})
    void invalidExitReceiptCannotOverwriteOriginalSnapshot(String change) throws Exception {
        exit(timedGame, "ABANDON", NOW.plusSeconds(50));
        exitReceipt(timedGame, id(), "ABANDON", "BETWEEN_QUESTIONS"); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET " + change + " WHERE action='ABANDON'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void preQuestionReceiptStillRequiresSessionFkAndCannotLoseOldCommandRequiredFields() throws Exception {
        prepare(untimedGame, "CREATED"); exit(untimedGame, "ABANDON", NOW);
        exitReceipt(untimedGame, id(), "ABANDON", "CREATED"); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET session_id=? WHERE action='ABANDON'", id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_sessions WHERE id=?", untimedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET question_number=NULL WHERE action='SUBMIT_ANSWER'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void requestNamespaceSpansOldCommandsAndBothExitsAndRejectedReceiptRollsBackRelease() throws Exception {
        UUID request = jdbc.queryForObject("SELECT request_id FROM game_presentation_commands WHERE session_id=? AND action='SUBMIT_ANSWER'", UUID.class, timedGame);
        var before = snapshot(); connection.setAutoCommit(false);
        try {
            exit(timedGame, "STOP", NOW.plusSeconds(50));
            assertThatThrownBy(() -> exitReceipt(timedGame, request, "STOP", "BETWEEN_QUESTIONS"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally { connection.rollback(); connection.setAutoCommit(true); }
        assertThat(snapshot()).isEqualTo(before);
        exit(timedGame, "STOP", NOW.plusSeconds(50));
        UUID exitRequest = id(); exitReceipt(timedGame, exitRequest, "STOP", "BETWEEN_QUESTIONS");
        // A valid ABANDON snapshot collides with an existing STOP receipt in the same namespace.
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,exit_from_phase,
                    timer_enabled,score,guaranteed_score,last_answered_at,inactivity_expires_at,result,finished_at)
                SELECT ?,session_id,request_id,'ABANDON',question_number,phase,presented_at,presentation_expires_at,
                    answer_started_at,expires_at,recorded_at,exit_from_phase,timer_enabled,guaranteed_score,
                    guaranteed_score,last_answered_at,inactivity_expires_at,'ABANDONED',finished_at
                FROM game_presentation_commands WHERE session_id=? AND request_id=?
                """, id(), timedGame, exitRequest)).isInstanceOf(DataIntegrityViolationException.class)
                .hasRootCauseInstanceOf(java.sql.SQLException.class)
                .satisfies(error -> assertThat(((java.sql.SQLException) error.getCause()).getSQLState()).isEqualTo("23505"));
        exit(untimedGame, "ABANDON", NOW.plusSeconds(50));
        exitReceipt(untimedGame, exitRequest, "ABANDON", "BETWEEN_QUESTIONS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE request_id=?", Integer.class, exitRequest)).isEqualTo(2);
    }

    private Map<String, List<Map<String, Object>>> snapshot() throws Exception {
        Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
        try (var tables = connection.getMetaData().getTables(null, "PUBLIC", null, new String[]{"TABLE"})) {
            while (tables.next()) {
                String table = tables.getString("TABLE_NAME");
                if (table.equals("flyway_schema_history")) continue;
                String order = table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : "id";
                result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + order));
            }
        }
        return result;
    }
}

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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** SQL-only coverage for new finalization constraints and populated V14 preservation. */
class GameAnswerMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-08T04:00:00.123456Z");
    private final UUID timedGame = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID untimedGame = id();
    private final UUID releasedGame = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:game-answer-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("15").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("14").load().migrate();
        seedLegacy();
        activate(timedGame, true);
        activate(untimedGame, false);
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,
                    phase,presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at)
                VALUES (?,?,?,'START_ANSWERING',1,'QUESTION_ACTIVE',?,?,?,?,?)
                """, id(), timedGame, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(10),
                NOW.plusSeconds(40), NOW.plusSeconds(10));
        if (!test.getTags().contains("upgradeV14")) flyway.migrate();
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
                outcome.equals("CORRECT") ? 100L : 0L, 0L,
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

    private void finalizeSession(UUID game, boolean won) {
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',active_player_id=NULL,score=?,guaranteed_score=0,
                    last_answered_at=?,result=?,finished_at=? WHERE id=?
                """, won ? 100L : 0L, NOW.plusSeconds(20), won ? "WON" : "LOST", NOW.plusSeconds(20), game);
    }

    @Test @Tag("fresh") void freshMigrationHasNoGameplaySeedAndUsesUuidAndAbsoluteTimes() throws Exception {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("15");
        for (String table : List.of("game_answers", "game_sessions", "game_session_questions", "game_rule_sets")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_ANSWERS", "ID")) {
            assertThat(columns.next()).isTrue();
            assertThat(columns.getString("TYPE_NAME")).isEqualTo("UUID");
        }
        for (String column : List.of("ANSWER_STARTED_AT", "EXPIRES_AT", "ANSWERED_AT")) {
            try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_ANSWERS", column)) {
                assertThat(columns.next()).isTrue();
                assertThat(columns.getInt("DATA_TYPE")).isEqualTo(java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
            }
        }
        flyway.validate();
    }

    @Test @Tag("upgradeV14") void populatedUpgradePreservesAllOldValuesAndHistoryAndRepeatsWithoutWrites() throws Exception {
        var before = snapshot();
        var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = snapshot();
        assertThat(after.remove("GAME_ANSWERS")).isEmpty();
        after.get("GAME_SESSIONS").forEach(row -> {
            assertThat(row.remove("SCORE")).isEqualTo(0L);
            assertThat(row.remove("GUARANTEED_SCORE")).isEqualTo(0L);
            for (String field : List.of("LAST_ANSWERED_AT", "RESULT", "FINISHED_AT")) assertThat(row.remove(field)).isNull();
        });
        after.get("GAME_PRESENTATION_COMMANDS").forEach(row -> {
            assertThat(row.remove("SELECTED_OPTION")).isNull();
            assertThat(row.remove("ANSWER_ID")).isNull();
        });
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .hasSize(history.size() + 1).containsAll(history);
        var upgraded = snapshot();
        var upgradedHistory = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(snapshot()).isEqualTo(upgraded);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .isEqualTo(upgradedHistory);
        flyway.validate();
    }

    @Test void savesCorrectWrongWinAndTimeoutWithUntimedNullDeadlineAndExactTimedBoundary() {
        UUID correct = answer(timedGame, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
        receipt(timedGame, id(), correct, "A", "BETWEEN_QUESTIONS");
        answer(timedGame, 2, "B", "WRONG", false, NOW.plusSeconds(40).minusNanos(1000));
        UUID win = answer(untimedGame, 1, "A", "CORRECT", true, NOW.plusDays(2));
        answer(releasedGame, 1, null, "TIMEOUT", false, NOW.plusSeconds(40));
        var saved = jdbc.queryForMap("SELECT * FROM game_answers WHERE id=?", win);
        assertThat(saved.get("EXPIRES_AT")).isNull();
        assertThat(saved.get("ANSWERED_AT")).isEqualTo(NOW.plusDays(2));
        assertThat(saved.get("WON")).isEqualTo(true);
        assertThat(((UUID) saved.get("ID")).version()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers", Integer.class)).isEqualTo(4);
    }

    @Test void oneFinalAnswerPerSelectedQuestionAndRestrictiveForeignKeysPreserveHistory() throws Exception {
        answer(timedGame, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
        var before = snapshot();
        assertThatThrownBy(() -> answer(timedGame, 1, "B", "WRONG", false, NOW.plusSeconds(21)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=1", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_sessions WHERE id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "question_number=3", "session_id='00000000-0000-0000-0000-000000000001'",
            "selected_option=NULL", "selected_option='E'", "correct_option='B'", "outcome='OTHER'",
            "timer_enabled=FALSE,expires_at=NULL", "expires_at=NULL",
            "answered_at=answer_started_at - INTERVAL '1' SECOND",
            "answered_at=expires_at", "outcome='TIMEOUT',selected_option=NULL,phase='FINISHED',answered_at=answer_started_at",
            "score=-1", "guaranteed_score=101", "phase='QUESTION_ACTIVE'", "won=TRUE",
            "outcome='WRONG',selected_option='B',phase='FINISHED'"
    })
    void invalidAnswerCannotOverwriteFinalization(String change) throws Exception {
        UUID answer = answer(timedGame, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_answers SET " + change + " WHERE id=?", answer))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void untimedTimeoutAndInventedDeadlineAreRejected() {
        assertThatThrownBy(() -> answer(untimedGame, 1, null, "TIMEOUT", false, NOW.plusDays(2)))
                .isInstanceOf(DataIntegrityViolationException.class);
        UUID answer = answer(untimedGame, 1, "A", "CORRECT", false, NOW.plusDays(2));
        assertThatThrownBy(() -> jdbc.update("UPDATE game_answers SET expires_at=? WHERE id=?", NOW.plusDays(3), answer))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM game_answers WHERE id=?", OffsetDateTime.class, answer)).isNull();
    }

    @Test void receiptsBindAnswerPayloadAndShareRequestNamespaceWithPresentation() throws Exception {
        UUID answer = answer(timedGame, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
        UUID request = jdbc.queryForObject("SELECT request_id FROM game_presentation_commands WHERE session_id=?", UUID.class, timedGame);
        var before = snapshot();
        assertThatThrownBy(() -> receipt(timedGame, request, answer, "A", "BETWEEN_QUESTIONS"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
        receipt(timedGame, id(), answer, "A", "BETWEEN_QUESTIONS");
        UUID otherAnswer = answer(untimedGame, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
        receipt(untimedGame, request, otherAnswer, "A", "BETWEEN_QUESTIONS");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_answers WHERE id=?", answer))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "selected_option='B'", "answer_id=NULL", "answer_id='00000000-0000-0000-0000-000000000001'",
            "question_number=2", "phase='FINISHED'", "action='OPEN_QUESTION'", "recorded_at=expires_at"
    })
    void invalidReceiptCannotChangeSavedPayloadOrResult(String change) throws Exception {
        UUID answer = answer(timedGame, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
        receipt(timedGame, id(), answer, "A", "BETWEEN_QUESTIONS");
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET " + change + " WHERE answer_id=?", answer))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void betweenQuestionAndTerminalStatesKeepTimingAndReleaseOnlyFinishedOwner() {
        jdbc.update("""
                UPDATE game_sessions SET phase='BETWEEN_QUESTIONS',score=100,guaranteed_score=100,
                    last_answered_at=? WHERE id=?
                """, NOW.plusSeconds(20), timedGame);
        var between = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", timedGame);
        assertThat(between.get("ACTIVE_PLAYER_ID")).isEqualTo(between.get("PLAYER_ID"));
        assertThat(between.get("EXPIRES_AT")).isEqualTo(NOW.plusSeconds(40));
        // A new presentation retains earned score/last-answer time while replacing the question window.
        jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',current_question_number=2,presented_at=?,
                    presentation_expires_at=?,answer_started_at=NULL,expires_at=NULL WHERE id=?
                """, NOW.plusSeconds(21), NOW.plusSeconds(31), timedGame);
        jdbc.update("""
                UPDATE game_sessions SET phase='QUESTION_ACTIVE',answer_started_at=?,expires_at=? WHERE id=?
                """, NOW.plusSeconds(25), NOW.plusSeconds(55), timedGame);
        assertThat(jdbc.queryForObject("SELECT score FROM game_sessions WHERE id=?", Long.class, timedGame)).isEqualTo(100L);
        finalizeSession(untimedGame, true);
        var finished = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", untimedGame);
        assertThat(finished.get("ACTIVE_PLAYER_ID")).isNull();
        assertThat(finished.get("EXPIRES_AT")).isNull();
        assertThat(finished.get("RESULT")).isEqualTo("WON");
        assertThat(finished.get("FINISHED_AT")).isEqualTo(NOW.plusSeconds(20));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "active_player_id=player_id", "result=NULL", "result='OTHER'", "finished_at=NULL",
            "finished_at=finished_at - INTERVAL '1' SECOND", "last_answered_at=NULL",
            "last_answered_at=answer_started_at - INTERVAL '1' SECOND,finished_at=answer_started_at - INTERVAL '1' SECOND",
            "score=100", "score=-1", "phase='BETWEEN_QUESTIONS',result=NULL,finished_at=NULL",
            "phase='QUESTION_ACTIVE'", "phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL"
    })
    void invalidTerminalStateIsRejectedWithoutChangingOtherRows(String change) throws Exception {
        finalizeSession(timedGame, false);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_sessions SET " + change + " WHERE id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void failedReceiptRollsBackAnswerAndScoreAndOwnerRelease() throws Exception {
        var before = snapshot();
        connection.setAutoCommit(false);
        try {
            UUID answer = answer(timedGame, 1, "B", "WRONG", false, NOW.plusSeconds(20));
            finalizeSession(timedGame, false);
            assertThatThrownBy(() -> receipt(timedGame, id(), answer, "A", "FINISHED"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            connection.rollback();
            connection.setAutoCommit(true);
        }
        assertThat(snapshot()).isEqualTo(before);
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

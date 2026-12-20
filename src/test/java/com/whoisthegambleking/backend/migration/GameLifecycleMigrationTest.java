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
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.SortedMap;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** New storage CHECKs, vendor backfill and populated V15 preservation require real isolated SQL. */
class GameLifecycleMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-08T04:00:00.123456Z");
    private final UUID timedGame = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID untimedGame = id();
    private final UUID releasedGame = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:game-lifecycle-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("17").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("15").load().migrate();
        seedLegacy();
        jdbc.update("UPDATE game_rule_sets SET inactivity_seconds=137");
        for (UUID game : List.of(timedGame, untimedGame)) {
            activate(game, !game.equals(untimedGame));
            UUID answer = answer(game, 1, "A", "CORRECT", false, NOW.plusSeconds(20));
            receipt(game, id(), answer, "A", "BETWEEN_QUESTIONS");
            jdbc.update("UPDATE game_sessions SET phase='BETWEEN_QUESTIONS',score=100,last_answered_at=? WHERE id=?",
                    NOW.plusSeconds(20), game);
        }
        if (!test.getTags().contains("upgradeV15")) flyway.migrate();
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

    @Test @Tag("fresh") void freshSchemaAddsAbsoluteTimeColumnsAndDueIndexesWithoutSeedingGameplay() throws Exception {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("17");
        for (String table : List.of("game_sessions", "game_session_questions", "game_answers", "game_presentation_commands", "game_rule_sets")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        for (String table : List.of("GAME_SESSIONS", "GAME_ANSWERS")) {
            String column = table.equals("GAME_SESSIONS") ? "INACTIVITY_EXPIRES_AT" : "RECORDED_AT";
            try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", table, column)) {
                assertThat(columns.next()).isTrue();
                assertThat(columns.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
                assertThat(columns.getInt("NULLABLE")).isEqualTo(table.equals("GAME_SESSIONS") ? 1 : 0);
            }
        }
        Map<String, SortedMap<Integer, String>> indexes = new LinkedHashMap<>();
        try (var rows = connection.getMetaData().getIndexInfo(null, "PUBLIC", "GAME_SESSIONS", false, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                if (name != null) indexes.computeIfAbsent(name, ignored -> new TreeMap<>())
                        .put(rows.getInt("ORDINAL_POSITION"), rows.getString("COLUMN_NAME"));
            }
        }
        assertThat(List.copyOf(indexes.get("IDX_GAME_SESSIONS_PRESENTATION_DUE").values()))
                .containsExactly("PHASE", "PRESENTATION_EXPIRES_AT", "ID");
        assertThat(List.copyOf(indexes.get("IDX_GAME_SESSIONS_ANSWER_DUE").values()))
                .containsExactly("PHASE", "TIMER_ENABLED", "EXPIRES_AT", "ID");
        assertThat(List.copyOf(indexes.get("IDX_GAME_SESSIONS_INACTIVITY_DUE").values()))
                .containsExactly("PHASE", "INACTIVITY_EXPIRES_AT", "ID");
        flyway.validate();
    }

    @Test @Tag("upgradeV15") void populatedUpgradeBackfillsOnlyNewFieldsAndPreservesEveryOldValueAndHistory() throws Exception {
        for (String state : List.of("CREATED", "PRESENTING", "QUESTION_ACTIVE", "UNTIMED_ACTIVE", "WON", "LOST", "LEGACY_TIMEOUT")) {
            additionalLegacyState(state);
        }
        var before = snapshot();
        var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        var after = snapshot();
        after.get("GAME_SESSIONS").forEach(row -> {
            Object deadline = row.remove("INACTIVITY_EXPIRES_AT");
            assertThat(deadline).isEqualTo(row.get("PHASE").equals("BETWEEN_QUESTIONS")
                    ? ((OffsetDateTime) row.get("LAST_ANSWERED_AT")).plusSeconds(137) : null);
        });
        after.get("GAME_ANSWERS").forEach(row -> assertThat(row.remove("RECORDED_AT")).isEqualTo(row.get("ANSWERED_AT")));
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .hasSize(history.size() + 2).containsAll(history);
        var migrated = snapshot();
        var migratedHistory = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(snapshot()).isEqualTo(migrated);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .isEqualTo(migratedHistory);
        assertThat(jdbc.queryForObject("SELECT id FROM game_sessions WHERE id=?", UUID.class, timedGame).version()).isEqualTo(4);
        flyway.validate();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void inactiveTerminalAwardsGuaranteeAndKeepsLastAnswerAndReceiptsInEitherTimingMode(boolean timed) throws Exception {
        UUID game = timed ? timedGame : untimedGame;
        var before = snapshot();
        inactive(game);
        var row = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", game);
        assertThat(row.get("LAST_ANSWERED_AT")).isEqualTo(NOW.plusSeconds(20));
        assertThat(row.get("FINISHED_AT")).isEqualTo(NOW.plusSeconds(157));
        assertThat(row.get("SCORE")).isEqualTo(0L); // Reached total was 100, but no guarantee had been earned.
        assertThat(row.get("ACTIVE_PLAYER_ID")).isNull();
        assertThat(row.get("RESULT")).isEqualTo("INACTIVITY");
        assertThat(row.get("EXPIRES_AT")).isEqualTo(timed ? NOW.plusSeconds(40) : null);
        var after = snapshot();
        assertThat(after.get("GAME_ANSWERS")).isEqualTo(before.get("GAME_ANSWERS"));
        assertThat(after.get("GAME_PRESENTATION_COMMANDS")).isEqualTo(before.get("GAME_PRESENTATION_COMMANDS"));
    }

    @ParameterizedTest @ValueSource(strings = {
            "active_player_id=player_id", "score=100", "finished_at=last_answered_at",
            "inactivity_expires_at=NULL", "inactivity_expires_at=last_answered_at,finished_at=last_answered_at",
            "last_answered_at=NULL", "result='WON'", "result=NULL"
    })
    void invalidInactivityTerminalCannotOverwriteAnyRow(String change) throws Exception {
        inactive(timedGame); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_sessions SET " + change + " WHERE id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void deadlineCannotBeMissingBetweenQuestionsOrCarriedIntoNextPresentation() throws Exception {
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_sessions SET inactivity_expires_at=NULL WHERE id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',current_question_number=2,presented_at=?,
                    presentation_expires_at=?,answer_started_at=NULL,expires_at=NULL WHERE id=?
                """, NOW.plusSeconds(30), NOW.plusSeconds(40), timedGame)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"NULL", "answered_at - INTERVAL '1' SECOND"})
    void recordingTimeCannotBeMissingOrBeforeItsAnswerEvent(String value) throws Exception {
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_answers SET recorded_at=" + value + " WHERE session_id=?", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void futureTimeoutStorageCanKeepEffectiveDeadlineAndLaterRecordingTimeSeparate() {
        jdbc.update("""
                UPDATE game_sessions SET phase='QUESTION_ACTIVE',current_question_number=2,presented_at=?,
                    presentation_expires_at=?,answer_started_at=?,expires_at=?,inactivity_expires_at=NULL WHERE id=?
                """, NOW.plusSeconds(30), NOW.plusSeconds(40), NOW.plusSeconds(35), NOW.plusSeconds(65), timedGame);
        jdbc.update("""
                INSERT INTO game_answers(id,session_id,question_number,selected_option,correct_option,outcome,timer_enabled,
                    answer_started_at,expires_at,answered_at,recorded_at,score,guaranteed_score,phase,won)
                VALUES (?,?,2,NULL,'A','TIMEOUT',TRUE,?,?,?,?,0,0,'FINISHED',FALSE)
                """, id(), timedGame, NOW.plusSeconds(35), NOW.plusSeconds(65), NOW.plusSeconds(65), NOW.plusSeconds(1000));
        var saved = jdbc.queryForMap("SELECT * FROM game_answers WHERE session_id=? AND question_number=2", timedGame);
        assertThat(saved.get("ANSWERED_AT")).isEqualTo(NOW.plusSeconds(65));
        assertThat(saved.get("RECORDED_AT")).isEqualTo(NOW.plusSeconds(1000));
    }

    @Test void rejectedRecordingWriteRollsBackAnInactivityRelease() throws Exception {
        var before = snapshot(); connection.setAutoCommit(false);
        try {
            inactive(timedGame);
            assertThatThrownBy(() -> jdbc.update("UPDATE game_answers SET recorded_at=answered_at - INTERVAL '1' SECOND WHERE session_id=?", timedGame))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            connection.rollback(); connection.setAutoCommit(true);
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

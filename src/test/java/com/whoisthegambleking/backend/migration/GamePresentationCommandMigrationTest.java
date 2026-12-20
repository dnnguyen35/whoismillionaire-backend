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

/** Receipt constraints and atomic writes require real SQL; only disposable H2 is used. */
class GamePresentationCommandMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-07T04:00:00.123456Z");
    private final UUID timedGame = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID untimedGame = id();
    private final UUID releasedGame = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:presentation-command-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("14").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("13").load().migrate();
        seedLegacy();
        if (!test.getTags().contains("upgradeV13")) flyway.migrate();
    }

    @AfterEach void dispose() throws Exception { if (connection != null) connection.close(); }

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

    private void receipt(UUID game, UUID request, String action, String phase,
                         OffsetDateTime start, OffsetDateTime deadline) {
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,
                    phase,presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at)
                VALUES (?,?,?,?,1,?,?,?,?,?,?)
                """, id(), game, request, action, phase, NOW, NOW.plusSeconds(10), start, deadline, NOW.plusSeconds(20));
    }

    @Test @Tag("fresh") void freshSchemaHasNoCommandsOrGameplaySeed() {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("14");
        for (String table : List.of("game_presentation_commands", "game_sessions", "game_session_questions", "game_rule_sets")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        flyway.validate();
    }

    @Test @Tag("upgradeV13") void populatedUpgradePreservesEveryOldRowAndMigrationChecksumAndIsRepeatable() throws Exception {
        jdbc.update("""
                UPDATE game_sessions SET phase='QUESTION_ACTIVE',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=? WHERE id=?
                """, NOW, NOW.plusSeconds(10), NOW.plusSeconds(10), NOW.plusSeconds(40), timedGame);
        var before = snapshot();
        var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = snapshot();
        assertThat(after.remove("GAME_PRESENTATION_COMMANDS")).isEmpty();
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                .hasSize(history.size() + 1).containsAll(history);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        flyway.validate();
    }

    @Test void savedResultsAllowPresentationEarlyOrLateActivationAndUntimedWithoutADeadline() {
        receipt(timedGame, id(), "OPEN_QUESTION", "PRESENTING", null, null);
        receipt(timedGame, id(), "START_ANSWERING", "QUESTION_ACTIVE", NOW.plusSeconds(3), NOW.plusSeconds(33));
        receipt(timedGame, id(), "OPEN_QUESTION", "QUESTION_ACTIVE", NOW.plusSeconds(10), NOW.plusSeconds(40));
        UUID request = id();
        receipt(untimedGame, request, "START_ANSWERING", "QUESTION_ACTIVE", NOW.plusSeconds(10), null);
        var saved = jdbc.queryForMap("SELECT * FROM game_presentation_commands WHERE request_id=?", request);
        assertThat(saved.get("ANSWER_STARTED_AT")).isEqualTo(NOW.plusSeconds(10));
        assertThat(saved.get("EXPIRES_AT")).isNull();
        assertThat(saved.get("RECORDED_AT")).isEqualTo(NOW.plusSeconds(20));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands", Integer.class)).isEqualTo(4);
    }

    @Test void requestUniquenessSpansActionsWithinSessionButAllowsOtherSessions() {
        UUID request = id();
        receipt(timedGame, request, "OPEN_QUESTION", "PRESENTING", null, null);
        var before = jdbc.queryForList("SELECT * FROM game_presentation_commands");
        assertThatThrownBy(() -> receipt(timedGame, request, "START_ANSWERING", "QUESTION_ACTIVE", NOW, NOW.plusSeconds(30)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands")).isEqualTo(before);
        receipt(untimedGame, request, "OPEN_QUESTION", "PRESENTING", null, null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands", Integer.class)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "action='ANSWER'", "question_number=0", "question_number=3",
            "session_id='00000000-0000-0000-0000-000000000001'", "phase='CREATED'",
            "action='START_ANSWERING'", "presentation_expires_at=presented_at",
            "recorded_at=DATEADD('SECOND',-1,presented_at)",
            "phase='QUESTION_ACTIVE'",
            "phase='QUESTION_ACTIVE',answer_started_at=DATEADD('SECOND',-1,presented_at)",
            "phase='QUESTION_ACTIVE',answer_started_at=DATEADD('SECOND',1,presentation_expires_at)",
            "phase='QUESTION_ACTIVE',answer_started_at=presentation_expires_at,expires_at=presentation_expires_at",
            "phase='QUESTION_ACTIVE',answer_started_at=presentation_expires_at,recorded_at=presented_at",
            "answer_started_at=presented_at", "expires_at=presentation_expires_at"
    })
    void invalidPayloadReferenceOrTimeShapeCannotOverwriteSavedResult(String change) {
        receipt(timedGame, id(), "OPEN_QUESTION", "PRESENTING", null, null);
        var before = jdbc.queryForList("SELECT * FROM game_presentation_commands");
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET " + change))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands")).isEqualTo(before);
    }

    @Test void receiptForeignKeyPreventsDeletingTheSavedSelectedQuestion() {
        receipt(timedGame, id(), "OPEN_QUESTION", "PRESENTING", null, null);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=1", timedGame))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions WHERE session_id=?", Integer.class, timedGame)).isEqualTo(2);
    }

    @Test void failedCommandRollsBackBothTimingAndReceipt() throws Exception {
        var before = snapshot();
        connection.setAutoCommit(false);
        try {
            jdbc.update("""
                    UPDATE game_sessions SET phase='PRESENTING',current_question_number=1,
                        presented_at=?,presentation_expires_at=? WHERE id=?
                    """, NOW, NOW.plusSeconds(10), timedGame);
            UUID request = id();
            receipt(timedGame, request, "OPEN_QUESTION", "PRESENTING", null, null);
            assertThatThrownBy(() -> receipt(timedGame, request, "OPEN_QUESTION", "PRESENTING", null, null))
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

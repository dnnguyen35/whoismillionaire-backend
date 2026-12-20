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
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real disposable SQL checks; no Spring context, network or persistent data. */
class GamePresentationMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-07T04:00:00.123456Z");
    private static final List<String> RUNTIME_FIELDS = List.of("PHASE", "CURRENT_QUESTION_NUMBER", "PRESENTED_AT",
            "PRESENTATION_EXPIRES_AT", "ANSWER_STARTED_AT", "EXPIRES_AT");
    // Populated legacy v4 keys must coexist with future UUIDv7 rows without rewrites.
    private final UUID timedGame = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID untimedGame = id();
    private final UUID releasedGame = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:presentation-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("13").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("12").load().migrate();
        seedLegacy();
        if (!test.getTags().contains("upgradeV12")) assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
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

    private void present(UUID game, int number) {
        jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',current_question_number=?,presented_at=?,presentation_expires_at=?
                WHERE id=?
                """, number, NOW.plusSeconds(1), NOW.plusSeconds(11), game);
    }

    private void activate(UUID game, OffsetDateTime started, OffsetDateTime deadline) {
        jdbc.update("UPDATE game_sessions SET phase='QUESTION_ACTIVE',answer_started_at=?,expires_at=? WHERE id=?", started, deadline, game);
    }

    @Test @Tag("fresh") void freshMigrationAddsTypedNullableTimingWithoutStartingOrSeedingAnyGame() throws Exception {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("13");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions", Integer.class)).isZero();
        for (String field : RUNTIME_FIELDS) {
            try (var column = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_SESSIONS", field)) {
                assertThat(column.next()).isTrue();
                if (field.equals("PHASE")) {
                    assertThat(column.getInt("DATA_TYPE")).isEqualTo(Types.VARCHAR);
                    assertThat(column.getInt("NULLABLE")).isZero();
                    assertThat(column.getString("COLUMN_DEF")).contains("CREATED");
                } else {
                    assertThat(column.getInt("DATA_TYPE")).isEqualTo(field.equals("CURRENT_QUESTION_NUMBER") ? Types.INTEGER : Types.TIMESTAMP_WITH_TIMEZONE);
                    assertThat(column.getInt("NULLABLE")).isEqualTo(1);
                }
            }
        }
    }

    @Test @Tag("upgradeV12") void populatedV12RowsGainOnlyCreatedAndNullRuntimeFieldsWhileAllOldDataAndHistorySurvive() {
        var before = snapshot();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var upgraded = snapshot();
        var projected = snapshot();
        projected.get("GAME_SESSIONS").forEach(row -> {
            assertThat(row.remove("PHASE")).isEqualTo("CREATED");
            for (String field : RUNTIME_FIELDS.subList(1, RUNTIME_FIELDS.size())) assertThat(row.remove(field)).isNull();
        });
        before.forEach((table, rows) -> {
            if (table.equals("flyway_schema_history")) assertThat(upgraded.get(table)).hasSize(rows.size() + 1).containsAll(rows);
            else assertThat(projected.get(table)).as(table).isEqualTo(rows);
        });
        assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, timedGame)).isEqualTo(3L);
        assertThat(timedGame.version()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, releasedGame)).isNull();
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        assertThat(snapshot()).isEqualTo(upgraded);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void validPresentationAndEarlyOrExactExpiryActivationRetainCorrectTimingShape(boolean timed) {
        UUID game = timed ? timedGame : untimedGame;
        present(game, 2);
        assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("PRESENTING");
        assertThat(jdbc.queryForObject("SELECT expires_at FROM game_sessions WHERE id=?", OffsetDateTime.class, game)).isNull();
        var started = NOW.plusSeconds(timed ? 5 : 11).withOffsetSameInstant(ZoneOffset.ofHours(7));
        activate(game, started, timed ? started.plusSeconds(30) : null);
        var row = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", game);
        assertThat(row.get("PHASE")).isEqualTo("QUESTION_ACTIVE");
        assertThat(row.get("CURRENT_QUESTION_NUMBER")).isEqualTo(2);
        assertThat(((OffsetDateTime) row.get("ANSWER_STARTED_AT")).toInstant()).isEqualTo(started.toInstant());
        if (timed) assertThat(((OffsetDateTime) row.get("EXPIRES_AT")).toInstant()).isEqualTo(started.plusSeconds(30).toInstant());
        else assertThat(row.get("EXPIRES_AT")).isNull();
    }

    @ParameterizedTest @ValueSource(strings = {"null-phase", "unknown-phase", "created-current", "released-presentation", "missing-current", "foreign-current",
            "missing-presentation-end", "before-creation", "empty-presentation-window", "presenting-answer-start",
            "answer-before-presented", "answer-after-presentation", "timed-null-deadline", "untimed-deadline",
            "zero-answer-window", "delete-current-question"})
    void rejectsInvalidOrIncompleteRuntimeStateWithoutChangingAnyRow(String scenario) {
        UUID game = scenario.equals("released-presentation") ? releasedGame
                : scenario.equals("foreign-current") || scenario.equals("untimed-deadline") ? untimedGame : timedGame;
        if (scenario.equals("foreign-current")) {
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=2", game);
        } else if (!scenario.equals("created-current") && !scenario.equals("released-presentation")) present(game, 1);
        var before = snapshot();
        assertThatThrownBy(() -> {
            switch (scenario) {
                case "null-phase" -> jdbc.update("UPDATE game_sessions SET phase=NULL WHERE id=?", game);
                case "unknown-phase" -> jdbc.update("UPDATE game_sessions SET phase='INVALID' WHERE id=?", game);
                case "created-current" -> jdbc.update("UPDATE game_sessions SET current_question_number=1 WHERE id=?", game);
                case "released-presentation" -> present(game, 1);
                case "missing-current" -> jdbc.update("UPDATE game_sessions SET current_question_number=NULL WHERE id=?", game);
                case "foreign-current" -> present(game, 2);
                case "missing-presentation-end" -> jdbc.update("UPDATE game_sessions SET presentation_expires_at=NULL WHERE id=?", game);
                case "before-creation" -> jdbc.update("UPDATE game_sessions SET presented_at=? WHERE id=?", NOW.minusSeconds(1), game);
                case "empty-presentation-window" -> jdbc.update("UPDATE game_sessions SET presentation_expires_at=presented_at WHERE id=?", game);
                case "presenting-answer-start" -> jdbc.update("UPDATE game_sessions SET answer_started_at=? WHERE id=?", NOW.plusSeconds(2), game);
                case "answer-before-presented" -> activate(game, NOW, NOW.plusSeconds(30));
                case "answer-after-presentation" -> activate(game, NOW.plusSeconds(12), NOW.plusSeconds(42));
                case "timed-null-deadline" -> activate(game, NOW.plusSeconds(2), null);
                case "untimed-deadline" -> activate(game, NOW.plusSeconds(2), NOW.plusYears(100));
                case "zero-answer-window" -> activate(game, NOW.plusSeconds(2), NOW.plusSeconds(2));
                case "delete-current-question" -> jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=1", game);
                default -> throw new AssertionError(scenario);
            }
        }).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void invalidLateActivationRollsBackAnEarlierValidPresentationUpdate() throws Exception {
        var before = snapshot(); connection.setAutoCommit(false);
        try {
            present(timedGame, 1);
            assertThatThrownBy(() -> activate(timedGame, NOW.plusSeconds(20), NOW.plusSeconds(50)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            connection.rollback();
        } finally { connection.rollback(); connection.setAutoCommit(true); }
        assertThat(snapshot()).isEqualTo(before);
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' ORDER BY TABLE_NAME", String.class)) {
            String order = table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : table.equals("flyway_schema_history") ? "\"installed_rank\"" : "id";
            result.put(table, jdbc.queryForList("SELECT * FROM \"" + table + "\" ORDER BY " + order));
        }
        return result;
    }
}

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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Disposable JDBC checks for constraints/upgrade behavior that mocks cannot establish. */
class GameSessionMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-07T04:00:00Z");
    private Connection connection;
    private Flyway flyway;
    private final UUID player = newId();
    private final UUID otherPlayer = newId();
    private final UUID rule = newId();
    private final UUID version = newId();
    private final UUID otherVersion = newId();
    private final UUID historicalVersion = newId();

    private static UUID newId() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void migrateDisposableDatabase(TestInfo test) throws SQLException {
        String url = "jdbc:h2:mem:game-session-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("12").load();
        boolean upgrade = test.getTags().contains("upgradeV11");
        Flyway.configure().configuration(flyway.getConfiguration()).target(upgrade ? "11" : "12").load().migrate();
        if (!upgrade) {
            assertThat(rows("game_sessions")).isEmpty();
            assertThat(rows("game_session_questions")).isEmpty();
        }
        execute("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'First player',?,?)", player, NOW, NOW);
        execute("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Second player',?,?)", otherPlayer, NOW, NOW);
        execute("""
                INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                    timed_allowed,untimed_allowed,default_timer_enabled,max_per_subcategory,created_at)
                VALUES (?,2,10,86400,TRUE,TRUE,TRUE,2,?)
                """, rule, NOW);
        for (int tier = 1; tier <= 3; tier++) execute(
                "INSERT INTO game_rule_tiers(id,rule_set_id,tier,question_count,answer_seconds) VALUES (?,?,?,?,30)",
                newId(), rule, tier, tier < 3 ? 1 : 0);
        for (int number = 1; number <= 2; number++) execute(
                "INSERT INTO game_rule_levels(id,rule_set_id,question_number,score,guaranteed) VALUES (?,?,?,?,FALSE)",
                newId(), rule, number, number * 100L);
        execute("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=1 WHERE mode='CHALLENGE'", rule, NOW);
        execute("INSERT INTO categories(id,code) VALUES (1,'FIXTURE')");
        execute("INSERT INTO subcategories(id,category_id,code) VALUES (1,1,'FIXTURE')");
        for (int number = 1; number <= 2; number++) execute(
                "INSERT INTO questions(id,source_id,status,current_version,created_at,updated_at) VALUES (?,?,'ACTIVE',?,?,?)",
                number, "FIXTURE_" + number, number == 1 ? 2 : 1, NOW, NOW);
        version(historicalVersion, 1, 1); version(version, 1, 2); version(otherVersion, 2, 1);
    }

    private void version(UUID id, long question, int number) throws SQLException {
        execute("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,1,1,1,'VN','Fixture question','A','B','C','D','A','Fixture explanation','fixture.concept',?,?)
                """, id, question, number, "a".repeat(64), NOW);
    }

    @AfterEach void dispose() throws SQLException { if (connection != null) connection.close(); }

    private UUID session(UUID owner, UUID request, UUID activeOwner, boolean timed) throws SQLException {
        UUID id = newId();
        execute("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,active_player_id,created_at)
                VALUES (?,?,?,'CHALLENGE',?,?,?,?)
                """, id, owner, rule, timed, request, activeOwner, NOW);
        return id;
    }

    private void question(UUID session, int number, long question, UUID version) throws SQLException {
        execute("INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,?,?,?)",
                newId(), session, number, question, version);
    }

    @Test void timingDefaultsAndHistoricalNullMarkersPermitHistoryButKeepOneActiveOwner() throws SQLException {
        UUID request = new UUID(0, 1);
        UUID active = session(player, request, player, false);
        question(active, 2, 2, otherVersion); question(active, 1, 1, historicalVersion);
        execute("UPDATE game_sessions SET active_player_id=NULL WHERE id=?", active);
        session(player, new UUID(0, 2), null, true);
        execute("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,create_request_id,active_player_id,created_at)
                VALUES (?,?,?,'CHALLENGE',?,?,?)
                """, newId(), player, rule, new UUID(0, 3), player, NOW);
        session(otherPlayer, request, otherPlayer, true);
        var sessions = rows("game_sessions");
        assertThat(sessions).hasSize(4);
        assertThat(sessions.stream().filter(row -> row.get("ACTIVE_PLAYER_ID") == null)).hasSize(2);
        assertThat(sessions.stream().filter(row -> row.get("ACTIVE_PLAYER_ID") != null))
                .allSatisfy(row -> {
                    assertThat(row.get("TIMER_ENABLED")).isEqualTo(true);
                    assertThat(row.get("REVISION")).isEqualTo(0L);
                });
        try (var query = connection.prepareStatement("SELECT question_version_id FROM game_session_questions WHERE session_id=? ORDER BY question_number")) {
            query.setObject(1, active);
            try (var result = query.executeQuery()) {
                assertThat(result.next()).isTrue(); assertThat(result.getObject(1)).isEqualTo(historicalVersion);
                assertThat(result.next()).isTrue(); assertThat(result.getObject(1)).isEqualTo(otherVersion);
                assertThat(result.next()).isFalse();
            }
        }
        try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_SESSIONS", "CREATED_AT")) {
            assertThat(columns.next()).isTrue(); assertThat(columns.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"second-active-untimed", "duplicate-released-request", "wrong-active-owner", "missing-player",
            "missing-rule", "null-request", "null-timing", "invalid-mode", "negative-revision", "duplicate-position",
            "duplicate-question-new-version", "wrong-version-pair", "question-number-zero", "question-number-101",
            "missing-session", "delete-rule", "delete-player", "delete-version", "delete-session"})
    void rejectsInvariantViolationsWithoutChangingExistingRows(String scenario) throws SQLException {
        UUID request = new UUID(0, 1);
        UUID id = session(player, request, player, true);
        question(id, 1, 1, historicalVersion);
        if (scenario.equals("duplicate-released-request")) execute("UPDATE game_sessions SET active_player_id=NULL WHERE id=?", id);
        if (scenario.equals("delete-rule")) {
            execute("DELETE FROM game_rule_levels WHERE rule_set_id=? AND question_number=1", rule);
            execute("DELETE FROM game_rule_levels WHERE rule_set_id=? AND question_number=2", rule);
            for (int tier = 1; tier <= 3; tier++) execute("DELETE FROM game_rule_tiers WHERE rule_set_id=? AND tier=?", rule, tier);
            execute("UPDATE game_rule_activations SET rule_set_id=NULL,activated_at=NULL,revision=0 WHERE mode='CHALLENGE'");
        }
        var before = snapshot();
        assertThatThrownBy(() -> {
            switch (scenario) {
                case "second-active-untimed" -> session(player, new UUID(0, 2), player, false);
                case "duplicate-released-request" -> session(player, request, player, false);
                case "wrong-active-owner" -> session(player, new UUID(0, 2), otherPlayer, true);
                case "missing-player" -> session(newId(), request, null, true);
                case "missing-rule" -> execute("UPDATE game_sessions SET rule_set_id=? WHERE id=?", newId(), id);
                case "null-request" -> execute("UPDATE game_sessions SET create_request_id=NULL WHERE id=?", id);
                case "null-timing" -> execute("UPDATE game_sessions SET timer_enabled=NULL WHERE id=?", id);
                case "invalid-mode" -> execute("UPDATE game_sessions SET mode='OTHER' WHERE id=?", id);
                case "negative-revision" -> execute("UPDATE game_sessions SET revision=-1 WHERE id=?", id);
                case "duplicate-position" -> question(id, 1, 2, otherVersion);
                case "duplicate-question-new-version" -> question(id, 2, 1, version);
                case "wrong-version-pair" -> question(id, 2, 2, version);
                case "question-number-zero" -> question(id, 0, 2, otherVersion);
                case "question-number-101" -> question(id, 101, 2, otherVersion);
                case "missing-session" -> question(newId(), 1, 2, otherVersion);
                case "delete-rule" -> execute("DELETE FROM game_rule_sets WHERE id=?", rule);
                case "delete-player" -> execute("DELETE FROM players WHERE id=?", player);
                case "delete-version" -> execute("DELETE FROM question_versions WHERE id=?", historicalVersion);
                case "delete-session" -> execute("DELETE FROM game_sessions WHERE id=?", id);
                default -> throw new AssertionError(scenario);
            }
        }).isInstanceOf(SQLException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void lateChildFailureRollsBackParentAndEarlierChildren() throws SQLException {
        var before = snapshot();
        connection.setAutoCommit(false);
        try {
            UUID id = session(player, new UUID(0, 1), player, true);
            question(id, 1, 1, historicalVersion);
            assertThatThrownBy(() -> question(id, 2, 2, version)).isInstanceOf(SQLException.class);
            connection.rollback();
        } finally {
            connection.rollback(); connection.setAutoCommit(true);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test @Tag("upgradeV11")
    void populatedV11UpgradePreservesAllExistingRowsAndHistoryAndRepeatsWithoutChanges() throws SQLException {
        var before = snapshot();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = snapshot();
        before.forEach((table, data) -> {
            if (table.equals("flyway_schema_history")) assertThat(after.get(table)).hasSize(data.size() + 1).containsAll(data);
            else assertThat(after.get(table)).as(table).isEqualTo(data);
        });
        assertThat(after.get("GAME_SESSIONS")).isEmpty();
        assertThat(after.get("GAME_SESSION_QUESTIONS")).isEmpty();
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        assertThat(snapshot()).isEqualTo(after);
    }

    private void execute(String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.length; index++) statement.setObject(index + 1, args[index]);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private List<Map<String, Object>> rows(String table) throws SQLException {
        if (!table.equals("flyway_schema_history")) table = table.toUpperCase(Locale.ROOT);
        String order = table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : table.equals("flyway_schema_history") ? "\"installed_rank\"" : "id";
        var result = new ArrayList<Map<String, Object>>();
        try (var statement = connection.createStatement();
             var values = statement.executeQuery("SELECT * FROM \"" + table + "\" ORDER BY " + order)) {
            while (values.next()) {
                var row = new LinkedHashMap<String, Object>();
                for (int index = 1; index <= values.getMetaData().getColumnCount(); index++) {
                    row.put(values.getMetaData().getColumnLabel(index), values.getObject(index));
                }
                result.add(row);
            }
        }
        return result;
    }

    private Map<String, List<Map<String, Object>>> snapshot() throws SQLException {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        try (var statement = connection.createStatement();
             var tables = statement.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' ORDER BY TABLE_NAME")) {
            while (tables.next()) {
                String table = tables.getString(1); result.put(table, rows(table));
            }
        }
        return result;
    }
}

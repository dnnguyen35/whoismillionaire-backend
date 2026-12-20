package com.whoisthegambleking.backend.migration;

import com.github.f4b6a3.uuid.UuidCreator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Direct JDBC writes bypass application validation; rejection must preserve every row. */
class AuthSessionConstraintTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-06T10:00:00.123456+07:00");
    private static final List<String> TABLES = List.of("accounts", "players", "auth_sessions", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    private Connection connection;
    private UUID guestId;
    private UUID accountPlayerId;
    private UUID existingSessionId;

    @BeforeEach
    void migrateAndSeedOnlyAnIsolatedInMemoryDatabase() throws SQLException {
        String url = "jdbc:h2:mem:auth-session-constraints-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).load().migrate();
        UUID account = newId();
        accountPlayerId = newId();
        guestId = newId();
        execute("INSERT INTO accounts(id,email,password_hash,created_at,updated_at,password_changed_at) VALUES (?,'fixture@example.test','fixture-hash',?,?,?)",
                account, NOW, NOW, NOW);
        execute("INSERT INTO players(id,account_id,nickname,created_at,updated_at) VALUES (?,?,'Linked player',?,?)",
                accountPlayerId, account, NOW, NOW);
        execute("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Guest player',?,?)", guestId, NOW, NOW);
        existingSessionId = insert(sessionValues());
    }

    @AfterEach
    void closeAndDisposeDatabase() throws SQLException {
        if (connection != null) connection.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "player_id", "principal_type", "created_at", "expires_at", "revision"})
    void rejectsNullRequiredColumns(String column) throws SQLException {
        var row = sessionValues();
        row.put(column, null);
        rejects("23502", () -> insert(row));
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(Arguments.of("principal_type", "", "23513"),
                Arguments.of("principal_type", "guest", "23513"),
                Arguments.of("principal_type", "ADMIN", "23513"),
                Arguments.of("principal_type", "UNKNOWN", "23513"),
                Arguments.of("principal_type", " ACCOUNT", "23513"),
                Arguments.of("principal_type", "TOO_LONG_TYPE", "22001"),
                Arguments.of("revision", -1L, "23513"),
                Arguments.of("expires_at", NOW.withOffsetSameInstant(ZoneOffset.UTC), "23513"),
                Arguments.of("expires_at", NOW.minusNanos(1000), "23513"),
                Arguments.of("revoked_at", NOW.minusNanos(1000), "23513"));
    }

    @ParameterizedTest
    @MethodSource("invalidFields")
    void rejectsInvalidValuesOnBothInsertAndUpdate(String column, Object value, String state) throws SQLException {
        var row = sessionValues();
        row.put(column, value);
        rejects(state, () -> insert(row));
        rejects(state, () -> execute("UPDATE auth_sessions SET " + column + " = ? WHERE id = ?", value, existingSessionId));
    }

    @Test
    void duplicatePrimaryKeyCannotOverwriteSession() throws SQLException {
        var row = sessionValues();
        row.put("id", existingSessionId);
        rejects("23505", () -> insert(row));
    }

    @Test
    void danglingPlayerIsRejectedOnInsertAndUpdate() throws SQLException {
        UUID missing = newId();
        var row = sessionValues();
        row.put("player_id", missing);
        rejects("23506", () -> insert(row));
        rejects("23506", () -> execute("UPDATE auth_sessions SET player_id = ? WHERE id = ?", missing, existingSessionId));
    }

    @Test
    void referencedGuestCannotBeDeletedOrHaveItsPrimaryKeyRewritten() throws SQLException {
        rejects("23503", () -> execute("DELETE FROM players WHERE id = ?", guestId));
        rejects("23503", () -> execute("UPDATE players SET id = ? WHERE id = ?", newId(), guestId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GUEST", "ACCOUNT"})
    void validKindsMultipleFamiliesAndRevisionDefaultRoundTrip(String kind) throws SQLException {
        var before = snapshot();
        var row = sessionValues();
        row.put("player_id", kind.equals("GUEST") ? guestId : accountPlayerId);
        row.put("principal_type", kind);
        row.remove("revision");
        row.remove("revoked_at");
        UUID first = insert(row);
        row.put("id", newId());
        UUID second = insert(row);
        var after = snapshot();
        assertThat(after.get("auth_sessions")).hasSize(3);
        assertThat(after.get("auth_sessions")).filteredOn(r -> first.equals(r.get("ID")) || second.equals(r.get("ID")))
                .hasSize(2).allSatisfy(stored -> {
                    assertThat(stored.get("PRINCIPAL_TYPE")).isEqualTo(kind);
                    assertThat(stored.get("PLAYER_ID")).isEqualTo(row.get("player_id"));
                    assertThat(stored.get("REVISION")).isEqualTo(0L);
                    assertThat(stored.get("REVOKED_AT")).isNull();
                    assertThat(((OffsetDateTime) stored.get("CREATED_AT")).toInstant()).isEqualTo(NOW.toInstant());
                    assertThat(((OffsetDateTime) stored.get("EXPIRES_AT")).toInstant()).isEqualTo(NOW.plusDays(7).toInstant());
                    assertThat(((UUID) stored.get("ID")).version()).isEqualTo(7);
                });
        for (String table : before.keySet()) {
            if (!table.equals("auth_sessions")) assertThat(after.get(table)).as(table).isEqualTo(before.get(table));
        }
        assertThat(after.get("auth_sessions")).containsAll(before.get("auth_sessions"));
    }

    @Test
    void revocationAtCreationAndAfterExpiryAndLargeRevisionAreValid() throws SQLException {
        var row = sessionValues();
        row.put("revoked_at", NOW.withOffsetSameInstant(ZoneOffset.UTC));
        row.put("revision", Long.MAX_VALUE);
        UUID id = insert(row);
        execute("UPDATE auth_sessions SET revoked_at = ? WHERE id = ?", NOW.plusDays(8), id);
        assertThat(snapshot().get("auth_sessions")).filteredOn(r -> id.equals(r.get("ID")))
                .singleElement().satisfies(stored -> {
                    assertThat(stored.get("REVISION")).isEqualTo(Long.MAX_VALUE);
                    assertThat(((OffsetDateTime) stored.get("REVOKED_AT")).toInstant()).isEqualTo(NOW.plusDays(8).toInstant());
                });
    }

    @Test
    void databaseDoesNotRequirePlayerUuidVersionSeven() throws SQLException {
        UUID legacy = UUID.fromString("ff9144e2-693e-4246-9a8d-0040b833a242");
        execute("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Legacy guest',?,?)", legacy, NOW, NOW);
        var row = sessionValues();
        row.put("player_id", legacy);
        UUID id = insert(row);
        assertThat(snapshot().get("auth_sessions")).filteredOn(r -> id.equals(r.get("ID")))
                .singleElement().satisfies(stored -> assertThat(stored.get("PLAYER_ID")).isEqualTo(legacy));
    }

    private Map<String, Object> sessionValues() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", newId());
        row.put("player_id", guestId);
        row.put("principal_type", "GUEST");
        row.put("created_at", NOW);
        row.put("expires_at", NOW.plusDays(7));
        row.put("revoked_at", null);
        row.put("revision", 0L);
        return row;
    }

    private UUID newId() {
        return UuidCreator.getTimeOrderedEpoch(NOW.toInstant());
    }

    private UUID insert(Map<String, Object> values) throws SQLException {
        String placeholders = String.join(", ", Collections.nCopies(values.size(), "?"));
        execute("INSERT INTO auth_sessions (" + String.join(", ", values.keySet()) + ") VALUES (" + placeholders + ")",
                values.values().toArray());
        return (UUID) values.get("id");
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private void rejects(String state, ThrowingCallable write) throws SQLException {
        var before = snapshot();
        assertThatThrownBy(write).isInstanceOf(SQLException.class)
                .satisfies(error -> assertThat(((SQLException) error).getSQLState()).isEqualTo(state));
        assertThat(snapshot()).isEqualTo(before);
    }

    private Map<String, List<Map<String, Object>>> snapshot() throws SQLException {
        var snapshot = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) snapshot.put(table, rows(table, "id"));
        snapshot.put("flyway", rows("\"flyway_schema_history\"", "\"installed_rank\""));
        return snapshot;
    }

    private List<Map<String, Object>> rows(String table, String orderBy) throws SQLException {
        var content = new ArrayList<Map<String, Object>>();
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT * FROM " + table + " ORDER BY " + orderBy)) {
            var metadata = rows.getMetaData();
            while (rows.next()) {
                var row = new LinkedHashMap<String, Object>();
                for (int i = 1; i <= metadata.getColumnCount(); i++) row.put(metadata.getColumnLabel(i), rows.getObject(i));
                content.add(row);
            }
        }
        return content;
    }
}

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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Direct writes deliberately bypass entity/service validation. Every rejected
 * statement must preserve the complete seven-table snapshot. */
class AccountPlayerConstraintTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-05T10:00:00.123456+07:00");
    private static final List<String> TABLES = List.of("accounts", "players", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    private Connection connection;
    private UUID accountId;
    private UUID linkedPlayerId;
    private UUID guestId;

    @BeforeEach
    void freshIsolatedDatabase() throws SQLException {
        String url = "jdbc:h2:mem:account-player-constraints-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).load().migrate();
        var account = accountValues();
        account.put("email", "existing@example.test");
        accountId = insert("accounts", account);
        var linked = playerValues();
        linked.put("account_id", accountId);
        linkedPlayerId = insert("players", linked);
        guestId = insert("players", playerValues());
    }

    @AfterEach
    void closeDatabase() throws SQLException {
        if (connection != null) connection.close();
    }

    @ParameterizedTest(name = "{0}.{1} rejects null")
    @MethodSource("requiredColumns")
    void rejectsMissingRequiredFields(String table, String column) throws SQLException {
        var values = values(table);
        values.put(column, null);
        rejects("23502", () -> insert(table, values));
    }

    static Stream<Arguments> requiredColumns() {
        return Stream.concat(
                Stream.of("id", "email", "password_hash", "role", "status", "revision",
                                "created_at", "updated_at", "password_changed_at")
                        .map(column -> Arguments.of("accounts", column)),
                Stream.of("id", "nickname", "avatar_code", "revision", "created_at", "updated_at")
                        .map(column -> Arguments.of("players", column)));
    }

    @ParameterizedTest(name = "invalid {0}.{1}: {2}")
    @MethodSource("invalidValues")
    void rejectsMalformedOrOversizedData(String table, String column, Object invalid, String sqlState) throws SQLException {
        var values = values(table);
        values.put(column, invalid);
        rejects(sqlState, () -> insert(table, values));
    }

    static Stream<Arguments> invalidValues() {
        var cases = new ArrayList<Arguments>();
        for (String email : List.of("", "   ", "UPPER@example.test", " player@example.test", "player@example.test ")) {
            cases.add(Arguments.of("accounts", "email", email, "23513"));
        }
        for (String hash : List.of("", "   ")) cases.add(Arguments.of("accounts", "password_hash", hash, "23513"));
        for (String role : List.of("GUEST", "player")) cases.add(Arguments.of("accounts", "role", role, "23513"));
        for (String status : List.of("DISABLED", "active")) cases.add(Arguments.of("accounts", "status", status, "23513"));
        for (String nickname : List.of("", " ", "A", " AB", "AB ")) {
            cases.add(Arguments.of("players", "nickname", nickname, "23513"));
        }
        for (String avatar : List.of("", "AVATAR_00", "AVATAR_13", "https://invalid")) {
            cases.add(Arguments.of("players", "avatar_code", avatar, "23513"));
        }
        cases.add(Arguments.of("accounts", "email", "a".repeat(255), "22001"));
        cases.add(Arguments.of("accounts", "password_hash", "a".repeat(256), "22001"));
        cases.add(Arguments.of("players", "nickname", "Đ".repeat(41), "22001"));
        cases.add(Arguments.of("players", "nickname", "😀".repeat(21), "22001"));
        for (String table : List.of("accounts", "players")) {
            cases.add(Arguments.of(table, "revision", -1L, "23513"));
            cases.add(Arguments.of(table, "updated_at", NOW.minusNanos(1000), "23513"));
        }
        cases.add(Arguments.of("accounts", "password_changed_at", NOW.minusNanos(1000), "23513"));
        cases.add(Arguments.of("accounts", "password_changed_at", NOW.plusNanos(1000), "23513"));
        return cases.stream();
    }

    @Test
    void rejectsDuplicateEmailAndBothPrimaryKeys() throws SQLException {
        var account = accountValues();
        account.put("email", "existing@example.test");
        rejects("23505", () -> insert("accounts", account));
        account.put("email", "different@example.test");
        account.put("id", accountId);
        rejects("23505", () -> insert("accounts", account));
        var player = playerValues();
        player.put("id", guestId);
        rejects("23505", () -> insert("players", player));
    }

    @Test
    void rejectsSecondPlayerLinkedToSameAccountOnInsertAndUpdate() throws SQLException {
        var player = playerValues();
        player.put("account_id", accountId);
        rejects("23505", () -> insert("players", player));
        rejects("23505", () -> execute("UPDATE players SET account_id = ? WHERE id = ?", accountId, guestId));
    }

    @Test
    void rejectsDanglingAccountReferencesOnInsertAndUpdate() throws SQLException {
        var missingId = newId();
        var player = playerValues();
        player.put("account_id", missingId);
        rejects("23506", () -> insert("players", player));
        rejects("23506", () -> execute("UPDATE players SET account_id = ? WHERE id = ?", missingId, guestId));
    }

    @Test
    void restrictsDeletionAndPrimaryKeyChangeOfReferencedAccount() throws SQLException {
        rejects("23503", () -> execute("DELETE FROM accounts WHERE id = ?", accountId));
        rejects("23503", () -> execute("UPDATE accounts SET id = ? WHERE id = ?", newId(), accountId));
    }

    @Test
    void rejectedUpdateOfLinkedProfilePreservesLinkAndEveryColumn() throws SQLException {
        rejects("23513", () -> execute("UPDATE players SET nickname = ' ', revision = revision + 1 WHERE id = ?", linkedPlayerId));
        rejects("23513", () -> execute("UPDATE accounts SET role = 'GUEST', revision = revision + 1 WHERE id = ?", accountId));
    }

    @Test
    void defaultsApplyAndMultipleNullLinksAndDuplicateNicknamesAreAllowed() throws SQLException {
        var account = accountValues();
        account.keySet().removeAll(List.of("role", "status", "revision"));
        var newAccountId = insert("accounts", account);
        var player = playerValues();
        player.keySet().removeAll(List.of("avatar_code", "revision", "account_id"));
        var newPlayerId = insert("players", player);

        var stored = snapshot();
        assertThat(stored.get("accounts")).filteredOn(row -> newAccountId.equals(row.get("ID")))
                .singleElement().satisfies(row -> {
                    assertThat(row.get("ROLE")).isEqualTo("PLAYER");
                    assertThat(row.get("STATUS")).isEqualTo("ACTIVE");
                    assertThat(row.get("REVISION")).isEqualTo(0L);
                });
        assertThat(stored.get("players")).filteredOn(row -> newPlayerId.equals(row.get("ID")))
                .singleElement().satisfies(row -> {
                    assertThat(row.get("AVATAR_CODE")).isEqualTo("AVATAR_01");
                    assertThat(row.get("REVISION")).isEqualTo(0L);
                    assertThat(row.get("ACCOUNT_ID")).isNull();
                });
        assertThat(stored.get("players")).filteredOn(row -> row.get("ACCOUNT_ID") == null).hasSize(2);
        assertThat(stored.get("players")).allSatisfy(row -> assertThat(row.get("NICKNAME")).isEqualTo("Khách chơi"));
    }

    @Test
    void acceptsDocumentedStorageBoundariesAndLockedAdmin() throws SQLException {
        var account = accountValues();
        account.put("email", "a".repeat(241) + "@example.test");
        account.put("password_hash", "h".repeat(255));
        account.put("role", "ADMIN");
        account.put("status", "LOCKED");
        account.put("revision", Long.MAX_VALUE);
        var id = insert("accounts", account);
        var player = playerValues();
        player.put("nickname", "Đ".repeat(40));
        player.put("account_id", id);
        insert("players", player);
        player = playerValues();
        player.put("nickname", "😀".repeat(20));
        insert("players", player);
        assertThat(snapshot().get("accounts")).hasSize(2).anySatisfy(row -> {
            assertThat(row.get("ID")).isEqualTo(id);
            assertThat(row.get("ROLE")).isEqualTo("ADMIN");
            assertThat(row.get("STATUS")).isEqualTo("LOCKED");
            assertThat(row.get("REVISION")).isEqualTo(Long.MAX_VALUE);
            assertThat(((String) row.get("EMAIL")).length()).isEqualTo(254);
        });
        assertThat(snapshot().get("players")).hasSize(4);
    }

    private Map<String, Object> values(String table) {
        return table.equals("accounts") ? accountValues() : playerValues();
    }

    private Map<String, Object> accountValues() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", newId());
        row.put("email", "new-" + newId() + "@example.test");
        row.put("password_hash", "{bcrypt}encoded-test-fixture");
        row.put("role", "PLAYER");
        row.put("status", "ACTIVE");
        row.put("revision", 0L);
        row.put("created_at", NOW);
        row.put("updated_at", NOW);
        row.put("password_changed_at", NOW);
        return row;
    }

    private Map<String, Object> playerValues() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", newId());
        row.put("account_id", null);
        row.put("nickname", "Khách chơi");
        row.put("avatar_code", "AVATAR_01");
        row.put("revision", 0L);
        row.put("created_at", NOW);
        row.put("updated_at", NOW);
        return row;
    }

    private UUID newId() {
        return UuidCreator.getTimeOrderedEpoch(NOW.toInstant());
    }

    private UUID insert(String table, Map<String, Object> values) throws SQLException {
        // Table/column names come only from the test's fixed allowlist.
        String placeholders = String.join(", ", Collections.nCopies(values.size(), "?"));
        execute("INSERT INTO " + table + " (" + String.join(", ", values.keySet()) + ") VALUES (" + placeholders + ")",
                values.values().toArray());
        return (UUID) values.get("id");
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) statement.setObject(index + 1, parameters[index]);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private void rejects(String state, ThrowingCallable write) throws SQLException {
        var before = snapshot();
        assertThatThrownBy(write).isInstanceOf(SQLException.class)
                .satisfies(error -> assertThat(((SQLException) error).getSQLState()).isEqualTo(state));
        assertThat(snapshot()).as("All rows survive a rejected statement unchanged").isEqualTo(before);
    }

    private Map<String, List<Map<String, Object>>> snapshot() throws SQLException {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) {
            var content = new ArrayList<Map<String, Object>>();
            try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT * FROM " + table + " ORDER BY id")) {
                var metadata = rows.getMetaData();
                while (rows.next()) {
                    var row = new LinkedHashMap<String, Object>();
                    for (int index = 1; index <= metadata.getColumnCount(); index++) {
                        row.put(metadata.getColumnLabel(index), rows.getObject(index));
                    }
                    content.add(row);
                }
            }
            result.put(table, content);
        }
        return result;
    }
}

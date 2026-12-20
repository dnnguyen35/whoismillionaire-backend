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
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class RefreshTokenMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-06T12:00:00.123456Z");
    private static final List<String> OLD_TABLES = List.of("accounts", "players", "auth_sessions", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    private Connection connection;
    private String databaseUrl;
    private UUID familyId;

    @BeforeEach
    void openDisposableDatabase(TestInfo test) throws SQLException {
        databaseUrl = "jdbc:h2:mem:refresh-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(databaseUrl, "sa", "");
        Flyway flyway = configuredFlyway();
        if (test.getTags().contains("upgrade")) {
            flyway = Flyway.configure().configuration(flyway.getConfiguration()).target("4").load();
        }
        flyway.migrate();
    }

    @AfterEach
    void closeDatabase() throws SQLException {
        if (connection != null) connection.close();
    }

    @Test
    void freshV5HasOnlyHashMetadataWithRequiredTypesKeysAndNoAutomaticTokens() throws SQLException {
        var columns = new LinkedHashMap<String, Map<String, Object>>();
        try (var rows = connection.getMetaData().getColumns(null, "PUBLIC", "REFRESH_TOKENS", null)) {
            while (rows.next()) columns.put(rows.getString("COLUMN_NAME"), Map.of(
                    "type", rows.getInt("DATA_TYPE"), "size", rows.getInt("COLUMN_SIZE"),
                    "nullable", rows.getInt("NULLABLE"), "typeName", rows.getString("TYPE_NAME")));
        }
        assertThat(columns.keySet()).containsExactlyInAnyOrder("ID", "FAMILY_ID", "GENERATION", "CREDENTIAL_HASH", "CREATED_AT", "USED_AT");
        assertThat(columns.get("ID").get("typeName")).isEqualTo("UUID");
        assertThat(columns.get("FAMILY_ID").get("typeName")).isEqualTo("UUID");
        assertThat(columns.get("GENERATION").get("type")).isEqualTo(Types.BIGINT);
        assertThat(columns.get("CREDENTIAL_HASH")).containsEntry("type", Types.CHAR).containsEntry("size", 64);
        for (String field : columns.keySet()) {
            assertThat(columns.get(field).get("nullable")).as(field)
                    .isEqualTo(field.equals("USED_AT") ? DatabaseMetaData.columnNullable : DatabaseMetaData.columnNoNulls);
        }
        for (String field : List.of("CREATED_AT", "USED_AT")) {
            assertThat(columns.get(field).get("type")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
        }
        var indexes = new LinkedHashMap<String, List<String>>();
        try (var rows = connection.getMetaData().getIndexInfo(null, "PUBLIC", "REFRESH_TOKENS", true, false)) {
            while (rows.next()) {
                if (rows.getString("COLUMN_NAME") != null) indexes.computeIfAbsent(rows.getString("INDEX_NAME"), ignored -> new ArrayList<>())
                        .add(rows.getString("COLUMN_NAME"));
            }
        }
        assertThat(indexes.values()).contains(List.of("ID"), List.of("CREDENTIAL_HASH"), List.of("FAMILY_ID", "GENERATION"));
        try (var rows = connection.getMetaData().getImportedKeys(null, "PUBLIC", "REFRESH_TOKENS")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString("PKTABLE_NAME")).isEqualTo("AUTH_SESSIONS");
            assertThat(rows.getString("FKCOLUMN_NAME")).isEqualTo("FAMILY_ID");
            assertThat(rows.getShort("DELETE_RULE")).isEqualTo((short) DatabaseMetaData.importedKeyRestrict);
            assertThat(rows.next()).isFalse();
        }
        assertThat(rows("refresh_tokens", "id")).isEmpty();
        assertThat(rows("INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'", "TABLE_NAME"))
                .hasSize(10); // Nine business tables plus Flyway history.
        assertThat(configuredFlyway().info().current().getVersion().getVersion()).isEqualTo("5");
        configuredFlyway().validate();
    }

    @Test
    @Tag("upgrade")
    void upgradesPopulatedV4PreservingOldRowsAndHistoryAndCanRepeatWithUsedHashes() throws SQLException {
        seedFamily();
        seedCatalog();
        var before = snapshot(false);
        assertThat(before.values()).allSatisfy(data -> assertThat(data).isNotEmpty());
        assertThat(configuredFlyway().migrate().migrationsExecuted).isEqualTo(1);
        for (String table : OLD_TABLES) assertThat(rows(table, "id")).isEqualTo(before.get(table));
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\""))
                .hasSize(before.get("flyway").size() + 1).containsAll(before.get("flyway"));
        assertThat(rows("refresh_tokens", "id")).isEmpty();
        insertToken(familyId, 0, "a".repeat(64), NOW);
        insertToken(familyId, 1, "b".repeat(64), null);
        var after = snapshot(true);
        assertThat(configuredFlyway().migrate().migrationsExecuted).isZero();
        assertThat(snapshot(true)).isEqualTo(after);
        configuredFlyway().validate();
    }

    @ParameterizedTest
    @ValueSource(strings = {"null-hash", "duplicate-hash", "duplicate-generation", "missing-family",
            "negative-generation", "use-before-creation", "delete-referenced-family"})
    void rejectsDistinctSchemaViolationsWithoutChangingStoredRows(String violation) throws SQLException {
        seedFamily();
        insertToken(familyId, 0, "a".repeat(64), null);
        var before = snapshot(true);
        SQLException error = catchThrowableOfType(SQLException.class, () -> {
            switch (violation) {
                case "null-hash" -> insertToken(familyId, 1, null, null);
                case "duplicate-hash" -> insertToken(familyId, 1, "a".repeat(64), null);
                case "duplicate-generation" -> insertToken(familyId, 0, "b".repeat(64), null);
                case "missing-family" -> insertToken(newId(), 1, "b".repeat(64), null);
                case "negative-generation" -> insertToken(familyId, -1, "b".repeat(64), null);
                case "use-before-creation" -> insertToken(familyId, 1, "b".repeat(64), NOW.minusNanos(1000));
                case "delete-referenced-family" -> execute("DELETE FROM auth_sessions WHERE id = ?", familyId);
                default -> throw new IllegalArgumentException(violation);
            }
        });
        String expected = switch (violation) {
            case "null-hash" -> "23502";
            case "duplicate-hash", "duplicate-generation" -> "23505";
            case "missing-family" -> "23506";
            case "delete-referenced-family" -> "23503";
            default -> "23513";
        };
        assertThat((Throwable) error).isNotNull();
        assertThat(error.getSQLState()).isEqualTo(expected);
        assertThat(snapshot(true)).isEqualTo(before);
    }

    private void seedFamily() throws SQLException {
        // Deliberate legacy UUIDv4 fixture: upgrading must preserve existing identifiers.
        UUID account = UUID.fromString("c079e6bf-444c-4f13-993f-f769019f8cc6");
        UUID player = UUID.fromString("135de59c-f6fe-471f-9edf-a8c8bf4d625b");
        execute("INSERT INTO accounts(id,email,password_hash,created_at,updated_at,password_changed_at) VALUES (?,'migration@example.test','fixture-hash',?,?,?)",
                account, NOW, NOW, NOW);
        execute("INSERT INTO players(id,account_id,nickname,created_at,updated_at) VALUES (?,?,'Legacy player',?,?)",
                player, account, NOW, NOW);
        familyId = newId();
        execute("INSERT INTO auth_sessions(id,player_id,principal_type,created_at,expires_at) VALUES (?,?,'ACCOUNT',?,?)",
                familyId, player, NOW, NOW.plusDays(7));
    }

    private void seedCatalog() throws SQLException {
        execute("INSERT INTO categories(code) VALUES ('REFRESH_UPGRADE')");
        Object category = rows("categories", "id").getFirst().get("ID");
        execute("INSERT INTO subcategories(category_id,code) VALUES (?,'REFRESH_SUBCATEGORY')", category);
        Object subcategory = rows("subcategories", "id").getFirst().get("ID");
        execute("INSERT INTO questions(source_id,current_version,created_at,updated_at) VALUES ('Q_REFRESH_UPGRADE',1,?,?)", NOW, NOW);
        Object question = rows("questions", "id").getFirst().get("ID");
        execute("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,
                region,question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'GLOBAL','Preserved question','One','Two','Three','Four','A','Explanation',
                'refresh_preserve',?,?)
                """, newId(), question, category, subcategory, "c".repeat(64), NOW);
        execute("INSERT INTO admin_audit_logs(id,actor_id,action,target_id,summary,created_at) VALUES (?,'fixture','IMPORT','Q_REFRESH_UPGRADE','Preserve me',?)",
                newId(), NOW);
    }

    private void insertToken(UUID family, long generation, String hash, OffsetDateTime usedAt) throws SQLException {
        execute("INSERT INTO refresh_tokens(id,family_id,generation,credential_hash,created_at,used_at) VALUES (?,?,?,?,?,?)",
                newId(), family, generation, hash, NOW, usedAt);
    }

    private Map<String, List<Map<String, Object>>> snapshot(boolean includeTokens) throws SQLException {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : OLD_TABLES) result.put(table, rows(table, "id"));
        if (includeTokens) result.put("refresh_tokens", rows("refresh_tokens", "id"));
        result.put("flyway", rows("\"flyway_schema_history\"", "\"installed_rank\""));
        return result;
    }

    private List<Map<String, Object>> rows(String table, String order) throws SQLException {
        var result = new ArrayList<Map<String, Object>>();
        try (var statement = connection.createStatement(); var data = statement.executeQuery("SELECT * FROM " + table + " ORDER BY " + order)) {
            while (data.next()) {
                var row = new LinkedHashMap<String, Object>();
                for (int index = 1; index <= data.getMetaData().getColumnCount(); index++) {
                    row.put(data.getMetaData().getColumnLabel(index), data.getObject(index));
                }
                result.add(row);
            }
        }
        return result;
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) statement.setObject(index + 1, parameters[index]);
            statement.executeUpdate();
        }
    }

    private UUID newId() {
        return UuidCreator.getTimeOrderedEpoch(NOW.toInstant());
    }

    private Flyway configuredFlyway() {
        return Flyway.configure().target("5").dataSource(databaseUrl, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).load();
    }
}

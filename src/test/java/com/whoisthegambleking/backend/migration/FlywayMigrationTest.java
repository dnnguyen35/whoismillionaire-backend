package com.whoisthegambleking.backend.migration;

import com.github.f4b6a3.uuid.UuidCreator;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInfo;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Real migration tests, independent of Spring, Docker, and external databases. */
class FlywayMigrationTest {
    private static final List<String> CATALOG_TABLES = List.of(
            "CATEGORIES", "SUBCATEGORIES", "QUESTIONS", "QUESTION_VERSIONS", "ADMIN_AUDIT_LOGS");
    private static final List<String> PRE_SESSION_TABLES = java.util.stream.Stream.concat(
            CATALOG_TABLES.stream(), java.util.stream.Stream.of("ACCOUNTS", "PLAYERS")).toList();
    private static final List<String> BUSINESS_TABLES = java.util.stream.Stream.concat(
            PRE_SESSION_TABLES.stream(), java.util.stream.Stream.of("AUTH_SESSIONS", "REFRESH_TOKENS", "PASSWORD_RESET_TOKENS", "PASSWORD_MAIL_OUTBOX")).toList();

    private Connection connection;
    private Flyway flyway;

    @BeforeEach
    void migrateFreshDatabase(TestInfo test) throws SQLException {
        String url = "jdbc:h2:mem:flyway-migration-" + UUID.randomUUID();
        // Keep this connection open while Flyway uses separate connections. Closing it
        // destroys this test's database; no DB_CLOSE_DELAY, shared state, or clean needed.
        connection = DriverManager.getConnection(url, "sa", "");
        assertThat(publicTables()).isEmpty();
        flyway = configuredFlyway(url);
        if (test.getTags().contains("upgrade")) {
            var legacy = Flyway.configure().configuration(flyway.getConfiguration()).target("2").load();
            assertThat(legacy.migrate().migrationsExecuted).isEqualTo(2);
        } else if (test.getTags().contains("upgradeV3")) {
            var legacy = Flyway.configure().configuration(flyway.getConfiguration()).target("3").load();
            assertThat(legacy.migrate().migrationsExecuted).isEqualTo(3);
        } else if (test.getTags().contains("upgradeV6")) {
            var legacy = Flyway.configure().configuration(flyway.getConfiguration()).target("6").load();
            assertThat(legacy.migrate().migrationsExecuted).isEqualTo(6);
        } else if (test.getTags().contains("upgradeV7")) {
            assertThat(Flyway.configure().configuration(flyway.getConfiguration()).target("7").load().migrate().migrationsExecuted).isEqualTo(7);
        } else if (test.getTags().contains("upgradeV8")) {
            assertThat(Flyway.configure().configuration(flyway.getConfiguration()).target("8").load().migrate().migrationsExecuted).isEqualTo(8);
        } else if (test.getTags().contains("upgradeV9")) {
            assertThat(Flyway.configure().configuration(flyway.getConfiguration()).target("9").load().migrate().migrationsExecuted).isEqualTo(9);
        } else if (test.getTags().contains("upgradeV10")) {
            assertThat(Flyway.configure().configuration(flyway.getConfiguration()).target("10").load().migrate().migrationsExecuted).isEqualTo(10);
        } else {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(31);
        }
    }

    @AfterEach
    void closeDatabase() throws SQLException {
        if (connection != null) connection.close();
    }

    @Test
    void appliesAllMigrationsInOrderAndValidatesTheirChecksums() {
        var applied = flyway.info().applied();
        assertThat(applied).extracting(m -> m.getVersion().getVersion()).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "25", "26", "27", "28", "29", "30", "31");
        assertThat(applied).extracting(MigrationInfo::getScript)
                .containsExactly("V1__question_catalog.sql", "V2__question_catalog_h2.sql", "V3__accounts_and_players.sql", "V4__auth_sessions.sql", "V5__refresh_tokens.sql", "V6__password_recovery.sql", "V7__verified_signup_receipt.sql", "V8__game_rule_versions.sql", "V9__game_rule_activation.sql", "V10__game_rule_listing_index.sql", "V11__rule_subcategory_limit.sql", "V12__game_session_creation.sql", "V13__game_presentation_timing.sql", "V14__game_presentation_commands.sql", "V15__game_answers.sql", "V16__game_lifecycle_storage.sql", "V17__game_inactivity_deadline_h2.sql", "V18__game_exit_results.sql", "V19__advisor_content.sql", "V20__audio_assets_and_upload_policy.sql", "V21__audio_upload_tickets_and_r2_locations.sql", "V22__audio_publication.sql", "V23__game_fifty_fifty.sql", "V24__game_audience.sql", "V25__game_phone_friend.sql", "V26__game_expert_panel.sql", "V27__game_history_index.sql", "V28__leaderboard_index.sql", "V29__question_reports.sql", "V30__system_game_rule_key.sql", "V31__active_question_stop.sql");
        assertThat(applied).allSatisfy(migration -> {
            assertThat(migration.getState()).isEqualTo(MigrationState.SUCCESS);
            assertThat(migration.getChecksum()).isNotNull();
        });
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("31");
        flyway.validate();
    }

    @Test
    void createsOnlyExpectedTablesAndDoesNotSeedBusinessData() throws SQLException {
        assertThat(publicTables()).containsExactlyInAnyOrder(
                "categories", "subcategories", "questions", "question_versions",
                "admin_audit_logs", "accounts", "players", "auth_sessions", "refresh_tokens", "password_reset_tokens", "password_mail_outbox", "game_rule_sets", "game_rule_tiers", "game_rule_levels", "game_rule_activations", "game_sessions", "game_session_questions", "game_presentation_commands", "game_answers", "advisors", "advisor_responses", "audio_upload_policies", "audio_assets", "audio_asset_locations", "audio_upload_tickets", "audio_publications", "game_fifty_fifty_uses", "game_audience_uses", "game_phone_friend_uses", "game_expert_panel_uses", "question_reports", "flyway_schema_history");
        for (String table : BUSINESS_TABLES) {
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong(1)).as("No automatic seed in %s", table).isZero();
            }
        }
    }

    @Test
    void preservesInternalIdentitySourceIdUuidAndAbsoluteTimeColumnTypes() throws SQLException {
        var id = column("QUESTIONS", "ID");
        assertThat(id.type()).isEqualTo(Types.BIGINT);
        assertThat(id.autoIncrement()).isTrue();
        assertThat(id.nullable()).isFalse();

        var sourceId = column("QUESTIONS", "SOURCE_ID");
        assertThat(sourceId.type()).isEqualTo(Types.VARCHAR);
        assertThat(sourceId.size()).isEqualTo(100);
        assertThat(sourceId.nullable()).isFalse();
        assertThat(column("QUESTION_VERSIONS", "ID").typeName()).isEqualTo("UUID");
        assertThat(column("ADMIN_AUDIT_LOGS", "ID").typeName()).isEqualTo("UUID");
        for (String table : List.of("QUESTIONS", "QUESTION_VERSIONS", "ADMIN_AUDIT_LOGS")) {
            var created = column(table, "CREATED_AT");
            assertThat(created.type()).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
            assertThat(created.nullable()).isFalse();
        }
        assertThat(column("QUESTIONS", "UPDATED_AT").type()).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
    }

    @Test
    void createsPrimaryAndUniqueKeysForCatalogAndVersionIdentity() throws SQLException {
        for (String table : BUSINESS_TABLES) {
            try (var keys = connection.getMetaData().getPrimaryKeys(null, "PUBLIC", table)) {
                assertThat(keys.next()).as("Primary key for %s", table).isTrue();
                assertThat(keys.getString("COLUMN_NAME")).isEqualTo("ID");
                assertThat(keys.next()).isFalse();
            }
        }
        assertThat(indexes("CATEGORIES", true).values()).contains(List.of("CODE"));
        assertThat(indexes("QUESTIONS", true).values()).contains(List.of("SOURCE_ID"));
        assertThat(indexes("QUESTION_VERSIONS", true).values()).contains(List.of("QUESTION_ID", "VERSION"));
        assertThat(indexes("ACCOUNTS", true).values()).contains(List.of("EMAIL"));
        assertThat(indexes("PLAYERS", true).values()).contains(List.of("ACCOUNT_ID"));
        assertThat(indexes("SUBCATEGORIES", true).values()).contains(
                List.of("CATEGORY_ID", "CODE"), List.of("ID", "CATEGORY_ID"));
    }

    @Test
    void createsForeignKeysIncludingMatchingSubcategoryAndCategory() throws SQLException {
        assertThat(foreignKeys("AUTH_SESSIONS")).containsExactly(
                List.of(new ForeignKeyColumn("PLAYERS", "PLAYER_ID", "ID")));
        try (var keys = connection.getMetaData().getImportedKeys(null, "PUBLIC", "AUTH_SESSIONS")) {
            assertThat(keys.next()).isTrue();
            assertThat(keys.getShort("DELETE_RULE")).isEqualTo((short) DatabaseMetaData.importedKeyRestrict);
        }
        assertThat(foreignKeys("PLAYERS")).containsExactly(
                List.of(new ForeignKeyColumn("ACCOUNTS", "ACCOUNT_ID", "ID")));
        try (var keys = connection.getMetaData().getImportedKeys(null, "PUBLIC", "PLAYERS")) {
            assertThat(keys.next()).isTrue();
            assertThat(keys.getShort("DELETE_RULE")).isEqualTo((short) DatabaseMetaData.importedKeyRestrict);
        }
        assertThat(foreignKeys("SUBCATEGORIES")).containsExactly(
                List.of(new ForeignKeyColumn("CATEGORIES", "CATEGORY_ID", "ID")));
        assertThat(foreignKeys("QUESTION_VERSIONS")).containsExactlyInAnyOrder(
                List.of(new ForeignKeyColumn("QUESTIONS", "QUESTION_ID", "ID")),
                List.of(new ForeignKeyColumn("CATEGORIES", "CATEGORY_ID", "ID")),
                List.of(new ForeignKeyColumn("SUBCATEGORIES", "SUBCATEGORY_ID", "ID"),
                        new ForeignKeyColumn("SUBCATEGORIES", "CATEGORY_ID", "CATEGORY_ID")));
    }

    @Test
    void createsNamedIndexesForStatusCategoriesDifficultyConceptAndAuditTime() throws SQLException {
        assertThat(indexes("AUTH_SESSIONS", false))
                .containsEntry("IDX_AUTH_SESSIONS_PLAYER", List.of("PLAYER_ID", "ID"));
        assertThat(indexes("ACCOUNTS", false)).containsEntry("IDX_ACCOUNTS_STATUS", List.of("STATUS", "ID"));
        assertThat(indexes("QUESTIONS", false)).containsEntry("IDX_QUESTIONS_STATUS", List.of("STATUS", "ID"));
        assertThat(indexes("QUESTION_VERSIONS", false))
                .containsEntry("IDX_VERSIONS_CATEGORY", List.of("CATEGORY_ID", "SUBCATEGORY_ID"))
                .containsEntry("IDX_VERSIONS_TIER_DIFFICULTY", List.of("TIER", "DIFFICULTY"))
                .containsEntry("IDX_VERSIONS_CONCEPT", List.of("CONCEPT_KEY"));
        assertThat(indexes("ADMIN_AUDIT_LOGS", false)).containsEntry("IDX_AUDIT_CREATED", List.of("CREATED_AT"));
    }

    @Test
    void installsChecksForStatusTierAnswerAndVendorSpecificConceptSyntax() throws SQLException {
        String sql = """
                SELECT tc.TABLE_NAME, tc.CONSTRAINT_NAME, cc.CHECK_CLAUSE
                FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc
                JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc
                  ON tc.CONSTRAINT_CATALOG = cc.CONSTRAINT_CATALOG
                 AND tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA
                 AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME
                WHERE tc.TABLE_SCHEMA = 'PUBLIC' AND tc.CONSTRAINT_TYPE = 'CHECK'
                """;
        var checks = new HashMap<String, List<String>>();
        boolean vendorCheck = false;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                checks.computeIfAbsent(rows.getString("TABLE_NAME"), ignored -> new ArrayList<>())
                        .add(rows.getString("CHECK_CLAUSE"));
                if ("CK_CONCEPT_KEY".equals(rows.getString("CONSTRAINT_NAME"))) {
                    assertThat(rows.getString("TABLE_NAME")).isEqualTo("QUESTION_VERSIONS");
                    vendorCheck = true;
                }
            }
        }
        assertThat(checks.get("ACCOUNTS"))
                .anyMatch(check -> check.contains("EMAIL") && check.contains("LOWER"))
                .anyMatch(check -> check.contains("PASSWORD_HASH"))
                .anyMatch(check -> check.contains("ROLE") && check.contains("ADMIN"))
                .anyMatch(check -> check.contains("STATUS") && check.contains("LOCKED"))
                .anyMatch(check -> check.contains("REVISION"))
                .anyMatch(check -> check.contains("UPDATED_AT") && check.contains("CREATED_AT"))
                .anyMatch(check -> check.contains("PASSWORD_CHANGED_AT") && check.contains("CREATED_AT"));
        assertThat(checks.get("PLAYERS"))
                .anyMatch(check -> check.contains("NICKNAME"))
                .anyMatch(check -> check.contains("AVATAR_01") && check.contains("AVATAR_12"))
                .anyMatch(check -> check.contains("REVISION"))
                .anyMatch(check -> check.contains("UPDATED_AT") && check.contains("CREATED_AT"));
        assertThat(vendorCheck).as("V2 concept-key syntax constraint").isTrue();
        assertThat(checks.get("QUESTIONS")).anyMatch(check -> check.contains("STATUS"));
        assertThat(checks.get("QUESTION_VERSIONS"))
                .anyMatch(check -> check.contains("TIER") && check.contains("DIFFICULTY"))
                .anyMatch(check -> check.contains("CORRECT_ANSWER"));
    }

    @Test
    void secondMigrationDoesNotChangeCommittedDataOrHistory() throws SQLException {
        seedCommittedData();
        seedAccountPlayerData();
        seedAuthSessionData();
        seedRefreshTokenData();
        seedPasswordRecoveryData();
        var dataBefore = businessData();
        var historyBefore = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(dataBefore.get("QUESTION_VERSIONS")).hasSize(2);
        assertThat(dataBefore.values()).allSatisfy(tableRows -> assertThat(tableRows).isNotEmpty());

        assertThat(flyway.migrate().migrationsExecuted).isZero();

        assertThat(businessData()).isEqualTo(dataBefore);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(historyBefore);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("31");
        assertThat(flyway.info().pending()).isEmpty();
        flyway.validate();
    }

    @Test
    void newFlywayInstancePreservesDataAndIdentitySequence() throws SQLException {
        long existingQuestionId = seedCommittedData();
        seedAccountPlayerData();
        seedAuthSessionData();
        seedRefreshTokenData();
        seedPasswordRecoveryData();
        var dataBefore = businessData();
        var historyBefore = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        var restartedFlyway = configuredFlyway(connection.getMetaData().getURL());

        assertThat(restartedFlyway.migrate().migrationsExecuted).isZero();
        assertThat(businessData()).isEqualTo(dataBefore);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(historyBefore);
        restartedFlyway.validate();

        long newQuestionId = insertAndGetId("""
                INSERT INTO questions(source_id, status, current_version, created_at, updated_at)
                VALUES (?, 'DRAFT', 1, ?, ?)
                """, "Q_AFTER_MIGRATE", seedTime(), seedTime());
        assertThat(newQuestionId).isGreaterThan(existingQuestionId);
        assertThat(rows("QUESTIONS", "ID")).hasSize(2)
                .containsAll(dataBefore.get("QUESTIONS"));
        assertThat(rows("QUESTION_VERSIONS", "ID")).isEqualTo(dataBefore.get("QUESTION_VERSIONS"));
    }

    @Test
    void accountPlayerColumnsMatchDesignAndRequiredNullability() throws SQLException {
        var expected = Map.of(
                "ACCOUNTS", List.of("ID", "EMAIL", "PASSWORD_HASH", "ROLE", "STATUS", "REVISION", "CREATED_AT", "UPDATED_AT", "PASSWORD_CHANGED_AT", "SIGNUP_ID", "SIGNUP_OWNER_HASH", "EMAIL_VERIFIED_AT"),
                "PLAYERS", List.of("ID", "ACCOUNT_ID", "NICKNAME", "AVATAR_CODE", "REVISION", "CREATED_AT", "UPDATED_AT"));
        for (var table : expected.entrySet()) {
            var actual = new ArrayList<String>();
            try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", table.getKey(), null)) {
                while (columns.next()) actual.add(columns.getString("COLUMN_NAME"));
            }
            assertThat(actual).containsExactlyElementsOf(table.getValue());
            for (String name : table.getValue()) {
                var metadata = column(table.getKey(), name);
                assertThat(metadata.nullable()).as("%s.%s", table.getKey(), name).isEqualTo(List.of("ACCOUNT_ID", "SIGNUP_ID", "SIGNUP_OWNER_HASH", "EMAIL_VERIFIED_AT").contains(name));
                if (name.equals("ID") || name.equals("ACCOUNT_ID") || name.equals("SIGNUP_ID")) {
                    assertThat(metadata.typeName()).isEqualTo("UUID");
                    assertThat(metadata.autoIncrement()).isFalse();
                } else if (name.endsWith("_AT")) {
                    assertThat(metadata.type()).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
                } else if (name.equals("REVISION")) {
                    assertThat(metadata.type()).isEqualTo(Types.BIGINT);
                } else if (name.equals("SIGNUP_OWNER_HASH")) {
                    assertThat(metadata.type()).isEqualTo(Types.CHAR);
                } else {
                    assertThat(metadata.type()).isEqualTo(Types.VARCHAR);
                }
            }
        }
        assertThat(column("ACCOUNTS", "EMAIL").size()).isEqualTo(254);
        assertThat(column("ACCOUNTS", "PASSWORD_HASH").size()).isEqualTo(255);
        assertThat(column("PLAYERS", "NICKNAME").size()).isEqualTo(40);
        assertThat(column("PLAYERS", "AVATAR_CODE").size()).isEqualTo(16);
    }

    @Test
    void newTablesAllowLinkedPlayerMultipleGuestsAndExpectedDefaults() throws SQLException {
        seedAccountPlayerData();
        for (String nickname : List.of("Đỗ".repeat(20), "😀".repeat(20))) {
            execute("INSERT INTO players(id, nickname, created_at, updated_at) VALUES (?, ?, ?, ?)",
                    UUID.randomUUID(), nickname, seedTime(), seedTime());
        }
        var accounts = rows("ACCOUNTS", "ID");
        assertThat(accounts).singleElement().satisfies(account -> {
            assertThat(account.get("ROLE")).isEqualTo("PLAYER");
            assertThat(account.get("STATUS")).isEqualTo("ACTIVE");
            assertThat(account.get("REVISION")).isEqualTo(0L);
        });
        var players = rows("PLAYERS", "ID");
        assertThat(players).hasSize(3).allSatisfy(player -> {
            assertThat(player.get("AVATAR_CODE")).isEqualTo("AVATAR_01");
            assertThat(player.get("REVISION")).isEqualTo(0L);
        });
        assertThat(players.stream().filter(player -> player.get("ACCOUNT_ID") == null).count()).isEqualTo(2);
    }

    @Test
    @Tag("upgrade")
    void upgradesVersionTwoWithoutChangingCatalogRowsOrAppliedHistory() throws SQLException {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("2");
        assertThat(publicTables()).doesNotContain("accounts", "players");
        long questionId = seedCommittedData();
        var before = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : CATALOG_TABLES) before.put(table, rows(table, "ID"));
        assertThat(before.values()).allSatisfy(data -> assertThat(data).isNotEmpty());
        var historyBefore = rows("\"flyway_schema_history\"", "\"installed_rank\"");

        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(29);

        for (String table : CATALOG_TABLES) assertThat(rows(table, "ID")).isEqualTo(before.get(table));
        assertThat(rows("ACCOUNTS", "ID")).isEmpty();
        assertThat(rows("PLAYERS", "ID")).isEmpty();
        assertThat(rows("AUTH_SESSIONS", "ID")).isEmpty();
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\""))
                .hasSize(historyBefore.size() + 29).containsAll(historyBefore);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("31");
        assertThat(flyway.info().pending()).isEmpty();
        flyway.validate();
        var upgraded = businessData();
        var historyUpgraded = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(businessData()).isEqualTo(upgraded);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(historyUpgraded);
        long next = insertAndGetId("INSERT INTO questions(source_id, current_version, created_at, updated_at) VALUES (?, 1, ?, ?)",
                "Q_AFTER_UPGRADE", seedTime(), seedTime());
        assertThat(next).isGreaterThan(questionId);
        assertThat(rows("QUESTIONS", "ID")).containsAll(before.get("QUESTIONS"));
    }

    @Test
    void authSessionColumnsAndNamedChecksMatchTheContract() throws SQLException {
        var names = new ArrayList<String>();
        try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", "AUTH_SESSIONS", null)) {
            while (columns.next()) names.add(columns.getString("COLUMN_NAME"));
        }
        assertThat(names).containsExactly("ID", "PLAYER_ID", "PRINCIPAL_TYPE", "CREATED_AT",
                "EXPIRES_AT", "REVOKED_AT", "REVISION");
        for (String name : names) {
            var metadata = column("AUTH_SESSIONS", name);
            assertThat(metadata.nullable()).as(name).isEqualTo(name.equals("REVOKED_AT"));
            assertThat(metadata.autoIncrement()).isFalse();
            if (name.equals("ID") || name.equals("PLAYER_ID")) {
                assertThat(metadata.typeName()).isEqualTo("UUID");
            } else if (name.endsWith("_AT")) {
                assertThat(metadata.type()).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
            } else if (name.equals("REVISION")) {
                assertThat(metadata.type()).isEqualTo(Types.BIGINT);
            } else {
                assertThat(metadata.type()).isEqualTo(Types.VARCHAR);
                assertThat(metadata.size()).isEqualTo(8);
            }
        }
        var checks = new HashMap<String, String>();
        try (var statement = connection.createStatement(); var result = statement.executeQuery("""
                SELECT tc.CONSTRAINT_NAME, cc.CHECK_CLAUSE
                FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS tc
                JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS cc
                  ON tc.CONSTRAINT_CATALOG = cc.CONSTRAINT_CATALOG
                 AND tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA
                 AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME
                WHERE tc.TABLE_SCHEMA = 'PUBLIC' AND tc.TABLE_NAME = 'AUTH_SESSIONS'
                  AND tc.CONSTRAINT_TYPE = 'CHECK'
                """)) {
            while (result.next()) checks.put(result.getString(1), result.getString(2));
        }
        assertThat(checks).hasSize(4);
        assertThat(checks.get("CK_AUTH_SESSIONS_PRINCIPAL_TYPE")).contains("GUEST", "ACCOUNT");
        assertThat(checks.get("CK_AUTH_SESSIONS_EXPIRES_AT")).contains("EXPIRES_AT", "CREATED_AT", ">");
        assertThat(checks.get("CK_AUTH_SESSIONS_REVOKED_AT")).contains("REVOKED_AT", "CREATED_AT", "IS NULL");
        assertThat(checks.get("CK_AUTH_SESSIONS_REVISION")).contains("REVISION", ">=", "0");
        try (var statement = connection.createStatement(); var result = statement.executeQuery("""
                SELECT COLUMN_NAME, COLUMN_DEFAULT FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_NAME = 'AUTH_SESSIONS'
                """)) {
            while (result.next()) {
                assertThat(result.getString("COLUMN_DEFAULT"))
                        .isEqualTo(result.getString("COLUMN_NAME").equals("REVISION") ? "0" : null);
            }
        }
    }

    @Test
    @Tag("upgradeV3")
    void upgradesVersionThreePreservingAllOldRowsHistoryAndLegacyGuestIdentity() throws SQLException {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("3");
        assertThat(publicTables()).doesNotContain("auth_sessions");
        seedCommittedData();
        seedAccountPlayerData();
        UUID legacyGuest = UUID.fromString("05986142-b3c5-4f18-bd50-61164d2514c2");
        execute("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Legacy guest',?,?)",
                legacyGuest, seedTime(), seedTime());
        var before = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : PRE_SESSION_TABLES) before.put(table, rows(table, "ID"));
        assertThat(before.values()).allSatisfy(data -> assertThat(data).isNotEmpty());
        var historyBefore = rows("\"flyway_schema_history\"", "\"installed_rank\"");

        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(28);

        for (String table : PRE_SESSION_TABLES) {
            var afterRows = rows(table, "ID");
            if (table.equals("ACCOUNTS")) afterRows.forEach(row -> {
                for (String column : List.of("SIGNUP_ID", "SIGNUP_OWNER_HASH", "EMAIL_VERIFIED_AT")) {
                    assertThat(row.get(column)).isNull();
                    row.remove(column);
                }
            });
            assertThat(afterRows).isEqualTo(before.get(table));
        }
        assertThat(rows("AUTH_SESSIONS", "ID")).isEmpty();
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\""))
                .hasSize(historyBefore.size() + 28).containsAll(historyBefore);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("31");
        assertThat(flyway.info().pending()).isEmpty();
        flyway.validate();
        UUID sessionId = UuidCreator.getTimeOrderedEpoch(seedTime().toInstant());
        execute("INSERT INTO auth_sessions(id,player_id,principal_type,created_at,expires_at) VALUES (?,?,'GUEST',?,?)",
                sessionId, legacyGuest, seedTime(), seedTime().plusDays(7));
        assertThat(rows("AUTH_SESSIONS", "ID")).singleElement().satisfies(session -> {
            assertThat(session.get("PLAYER_ID")).isEqualTo(legacyGuest);
            assertThat(((UUID) session.get("PLAYER_ID")).version()).isEqualTo(4);
            assertThat(((UUID) session.get("ID")).version()).isEqualTo(7);
        });
        var after = businessData();
        var historyAfter = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        var restarted = configuredFlyway(connection.getMetaData().getURL());
        assertThat(restarted.migrate().migrationsExecuted).isZero();
        assertThat(businessData()).isEqualTo(after);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(historyAfter);
        restarted.validate();
    }

    @Test
    @Tag("upgradeV6")
    void v6UpgradePreservesPopulatedDataAndDoesNotMarkLegacyAccountsVerified() throws SQLException {
        seedCommittedData(); seedAccountPlayerData(); seedAuthSessionData(); seedRefreshTokenData(); seedPasswordRecoveryData();
        var before = businessData();
        var history = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(25);
        var after = businessData();
        after.get("ACCOUNTS").forEach(row -> {
            for (String field : List.of("SIGNUP_ID", "SIGNUP_OWNER_HASH", "EMAIL_VERIFIED_AT")) {
                assertThat(row.get(field)).isNull(); row.remove(field);
            }
        });
        assertThat(after).isEqualTo(before);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\""))
                .hasSize(history.size() + 25).containsAll(history);
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
    }

    @Test
    @Tag("upgradeV7")
    void v7UpgradeAddsEmptyRuleTablesAndPreservesPopulatedAccountsReceiptsAndHistory() throws SQLException {
        seedCommittedData(); seedAccountPlayerData(); seedAuthSessionData(); seedRefreshTokenData(); seedPasswordRecoveryData();
        execute("UPDATE accounts SET signup_id=?,signup_owner_hash=?,email_verified_at=created_at WHERE id=?",
                UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), "e".repeat(64), rows("ACCOUNTS", "ID").getFirst().get("ID"));
        var before = businessData();
        var history = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(24);
        assertThat(businessData()).isEqualTo(before);
        for (String table : List.of("GAME_RULE_SETS", "GAME_RULE_TIERS", "GAME_RULE_LEVELS")) {
            assertThat(rows(table, "ID")).isEmpty();
        }
        var afterHistory = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(afterHistory).hasSize(history.size() + 24).containsAll(history);
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        assertThat(businessData()).isEqualTo(before);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(afterHistory);
    }

    @Test
    @Tag("upgradeV8")
    void v8UpgradePreservesRulesAndBusinessHistoryAndSeedsOnlyInactiveModeMetadata() throws SQLException {
        seedCommittedData(); seedAccountPlayerData(); seedAuthSessionData(); seedRefreshTokenData(); seedPasswordRecoveryData();
        UUID ruleId = UuidCreator.getTimeOrderedEpoch(seedTime().toInstant());
        execute("INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,timed_allowed,untimed_allowed,default_timer_enabled,created_at) VALUES (?,1,10,86400,TRUE,TRUE,TRUE,?)", ruleId, seedTime());
        for (int tier = 1; tier <= 3; tier++) {
            execute("INSERT INTO game_rule_tiers(id,rule_set_id,tier,question_count,answer_seconds) VALUES (?,?,?,?,30)",
                    UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), ruleId, tier, tier == 1 ? 1 : 0);
        }
        execute("INSERT INTO game_rule_levels(id,rule_set_id,question_number,score,guaranteed) VALUES (?,?,1,100,FALSE)",
                UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), ruleId);
        var before = businessData();
        for (String table : List.of("GAME_RULE_SETS", "GAME_RULE_TIERS", "GAME_RULE_LEVELS")) before.put(table, rows(table, "ID"));
        var history = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(23);
        assertPreservedRows(before);
        var metadata = rows("GAME_RULE_ACTIVATIONS", "MODE");
        assertThat(metadata).singleElement().satisfies(row -> {
            assertThat(row.get("MODE")).isEqualTo("CHALLENGE");
            assertThat(row.get("RULE_SET_ID")).isNull();
            assertThat(row.get("ACTIVATED_AT")).isNull();
            assertThat(row.get("REVISION")).isEqualTo(0L);
        });
        var afterHistory = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(afterHistory).hasSize(history.size() + 23).containsAll(history);
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        assertPreservedRows(before);
        assertThat(rows("GAME_RULE_ACTIVATIONS", "MODE")).isEqualTo(metadata);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(afterHistory);
    }

    @Test
    @Tag("upgradeV9")
    void v9UpgradeAddsStableListingIndexAndPreservesActiveRulesAndHistory() throws SQLException {
        seedCommittedData(); seedAccountPlayerData(); seedAuthSessionData(); seedRefreshTokenData(); seedPasswordRecoveryData();
        UUID id = UuidCreator.getTimeOrderedEpoch(seedTime().toInstant());
        execute("INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,timed_allowed,untimed_allowed,default_timer_enabled,created_at) VALUES (?,1,10,86400,TRUE,TRUE,TRUE,?)", id, seedTime());
        for (int tier = 1; tier <= 3; tier++) execute("INSERT INTO game_rule_tiers(id,rule_set_id,tier,question_count,answer_seconds) VALUES (?,?,?,?,30)",
                UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), id, tier, tier == 1 ? 1 : 0);
        execute("INSERT INTO game_rule_levels(id,rule_set_id,question_number,score,guaranteed) VALUES (?,?,1,100,TRUE)", UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), id);
        execute("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=1 WHERE mode='CHALLENGE'", id, seedTime());
        var before = businessData();
        for (String table : List.of("GAME_RULE_SETS", "GAME_RULE_TIERS", "GAME_RULE_LEVELS")) before.put(table, rows(table, "ID"));
        var activation = rows("GAME_RULE_ACTIVATIONS", "MODE");
        var history = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(22);
        assertThat(indexes("GAME_RULE_SETS", false).values()).contains(List.of("CREATED_AT", "ID"));
        assertPreservedRows(before);
        assertThat(rows("GAME_RULE_ACTIVATIONS", "MODE")).isEqualTo(activation);
        var afterHistory = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(afterHistory).hasSize(history.size() + 22).containsAll(history);
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        assertPreservedRows(before);
        assertThat(rows("GAME_RULE_ACTIVATIONS", "MODE")).isEqualTo(activation);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(afterHistory);
    }

    @Test
    @Tag("upgradeV10")
    void v10UpgradeAddsDefaultCapAndPreservesLegacyRuleColumnsActiveStateAndHistory() throws SQLException {
        seedCommittedData(); seedAccountPlayerData(); seedAuthSessionData(); seedRefreshTokenData(); seedPasswordRecoveryData();
        UUID id = UUID.fromString("8e0b8b12-21b9-4e18-8201-505a4a193c8a");
        execute("INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,timed_allowed,untimed_allowed,default_timer_enabled,created_at) VALUES (?,1,10,86400,TRUE,TRUE,TRUE,?)", id, seedTime());
        for (int tier = 1; tier <= 3; tier++) execute("INSERT INTO game_rule_tiers(id,rule_set_id,tier,question_count,answer_seconds) VALUES (?,?,?,?,30)",
                UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), id, tier, tier == 1 ? 1 : 0);
        execute("INSERT INTO game_rule_levels(id,rule_set_id,question_number,score,guaranteed) VALUES (?,?,1,100,TRUE)", UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), id);
        execute("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=1 WHERE mode='CHALLENGE'", id, seedTime());
        var before = businessData();
        for (String table : List.of("GAME_RULE_SETS", "GAME_RULE_TIERS", "GAME_RULE_LEVELS")) before.put(table, rows(table, "ID"));
        var activation = rows("GAME_RULE_ACTIVATIONS", "MODE");
        var history = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(21);
        assertThat(column("GAME_RULE_SETS", "MAX_PER_SUBCATEGORY").type()).isEqualTo(Types.INTEGER);
        assertThat(column("GAME_RULE_SETS", "MAX_PER_SUBCATEGORY").nullable()).isFalse();
        assertPreservedRows(before);
        var upgraded = rows("GAME_RULE_SETS", "ID");
        assertThat(upgraded).singleElement().satisfies(row -> {
            assertThat(row.get("ID")).isEqualTo(id); assertThat(row.get("MAX_PER_SUBCATEGORY")).isEqualTo(2);
        });
        assertThat(rows("GAME_RULE_ACTIVATIONS", "MODE")).isEqualTo(activation);
        var afterHistory = rows("\"flyway_schema_history\"", "\"installed_rank\"");
        assertThat(afterHistory).hasSize(history.size() + 21).containsAll(history);
        assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        assertThat(rows("GAME_RULE_SETS", "ID")).isEqualTo(upgraded);
        assertThat(rows("GAME_RULE_ACTIVATIONS", "MODE")).isEqualTo(activation);
        assertThat(rows("\"flyway_schema_history\"", "\"installed_rank\"")).isEqualTo(afterHistory);
    }

    private void assertPreservedRows(Map<String, List<Map<String, Object>>> before) throws SQLException {
        for (var entry : before.entrySet()) {
            var after = rows(entry.getKey(), "ID");
            if (entry.getKey().equals("GAME_RULE_SETS") && !entry.getValue().isEmpty()
                    && !entry.getValue().getFirst().containsKey("SYSTEM_KEY")) {
                after.forEach(row -> assertThat(row.remove("SYSTEM_KEY")).isNull());
            }
            if (entry.getKey().equals("GAME_RULE_SETS") && !entry.getValue().isEmpty()
                    && !entry.getValue().getFirst().containsKey("MAX_PER_SUBCATEGORY")) {
                after.forEach(row -> assertThat(row.remove("MAX_PER_SUBCATEGORY")).isEqualTo(2));
            }
            assertThat(after).isEqualTo(entry.getValue());
        }
    }

    private void seedPasswordRecoveryData() throws SQLException {
        UUID accountId = (UUID) rows("ACCOUNTS", "ID").getFirst().get("ID");
        UUID tokenId = UuidCreator.getTimeOrderedEpoch(seedTime().toInstant());
        execute("INSERT INTO password_reset_tokens(id,account_id,credential_hash,created_at,expires_at) VALUES (?,?,?,?,?)",
                tokenId, accountId, "c".repeat(64), seedTime(), seedTime().plusMinutes(15));
        execute("INSERT INTO password_mail_outbox(id,reset_token_id,encrypted_credential,created_at,next_attempt_at) VALUES (?,?,?,?,?)",
                UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), tokenId, "ciphertext-fixture", seedTime(), seedTime());
    }

    private void seedAuthSessionData() throws SQLException {
        UUID playerId;
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT id FROM players WHERE account_id IS NOT NULL")) {
            assertThat(result.next()).isTrue();
            playerId = result.getObject(1, UUID.class);
        }
        execute("""
                INSERT INTO auth_sessions(id,player_id,principal_type,created_at,expires_at,revision)
                VALUES (?,?,'ACCOUNT',?,?,3)
                """, UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), playerId, seedTime(), seedTime().plusDays(7));
    }

    private void seedRefreshTokenData() throws SQLException {
        UUID familyId = (UUID) rows("AUTH_SESSIONS", "ID").getFirst().get("ID");
        execute("INSERT INTO refresh_tokens(id,family_id,generation,credential_hash,created_at) VALUES (?,?,0,?,?)",
                UuidCreator.getTimeOrderedEpoch(seedTime().toInstant()), familyId, "a".repeat(64), seedTime());
    }

    private void seedAccountPlayerData() throws SQLException {
        UUID accountId = UUID.randomUUID();
        execute("INSERT INTO accounts(id, email, password_hash, created_at, updated_at, password_changed_at) VALUES (?, ?, ?, ?, ?, ?)",
                accountId, "migration@example.test", "test-encoded-hash", seedTime(), seedTime(), seedTime());
        execute("INSERT INTO players(id, account_id, nickname, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), accountId, "Migration player", seedTime(), seedTime());
    }

    private Flyway configuredFlyway(String url) {
        return Flyway.configure()
                .dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true)
                .validateOnMigrate(true)
                .load();
    }

    private long seedCommittedData() throws SQLException {
        connection.setAutoCommit(false);
        long categoryId = insertAndGetId("INSERT INTO categories(code) VALUES (?)", "MIGRATION_TEST");
        long subcategoryId = insertAndGetId("INSERT INTO subcategories(category_id, code) VALUES (?, ?)",
                categoryId, "HISTORY");
        long questionId = insertAndGetId("""
                INSERT INTO questions(source_id, status, current_version, revision, created_at, updated_at)
                VALUES (?, 'ACTIVE', 2, 5, ?, ?)
                """, "Q_MIGRATION_TEST", seedTime().minusDays(1), seedTime());
        for (int version = 1; version <= 2; version++) {
            execute("""
                    INSERT INTO question_versions(id, question_id, version, tier, difficulty,
                        category_id, subcategory_id, region, question_text, option_a, option_b,
                        option_c, option_d, correct_answer, explanation, concept_key, content_hash, created_at)
                    VALUES (?, ?, ?, 1, 2, ?, ?, 'VN', ?, 'one', 'two', 'three', 'four',
                        'B', ?, 'migration.test.history', ?, ?)
                    """, UUID.randomUUID(), questionId, version, categoryId, subcategoryId,
                    "Question version " + version, "Explanation version " + version,
                    Integer.toString(version).repeat(64), seedTime().minusDays(2 - version));
        }
        execute("""
                INSERT INTO admin_audit_logs(id, actor_id, action, target_id, summary, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), "migration-test-admin", "QUESTION_IMPORT", "Q_MIGRATION_TEST",
                "Migration preservation fixture", seedTime());
        connection.commit();
        connection.setAutoCommit(true);
        return questionId;
    }

    private OffsetDateTime seedTime() {
        return OffsetDateTime.parse("2026-12-05T08:00:00+07:00");
    }

    private long insertAndGetId(String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            assertThat(statement.executeUpdate()).isEqualTo(1);
            try (var keys = statement.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                return keys.getLong(1);
            }
        }
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private Map<String, List<Map<String, Object>>> businessData() throws SQLException {
        var snapshot = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : BUSINESS_TABLES) snapshot.put(table, rows(table, "ID"));
        return snapshot;
    }

    private List<Map<String, Object>> rows(String table, String orderBy) throws SQLException {
        var snapshot = new ArrayList<Map<String, Object>>();
        // Identifiers come exclusively from constants in this test, never external input.
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY " + orderBy)) {
            var metadata = rows.getMetaData();
            while (rows.next()) {
                var row = new LinkedHashMap<String, Object>();
                for (int i = 1; i <= metadata.getColumnCount(); i++)
                    row.put(metadata.getColumnLabel(i), rows.getObject(i));
                snapshot.add(row);
            }
        }
        return snapshot;
    }

    private List<String> publicTables() throws SQLException {
        var tables = new ArrayList<String>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'")) {
            while (rows.next()) tables.add(rows.getString(1).toLowerCase(Locale.ROOT));
        }
        return tables;
    }

    private Column column(String table, String name) throws SQLException {
        try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", table, name)) {
            assertThat(columns.next()).as("Column %s.%s", table, name).isTrue();
            return new Column(columns.getInt("DATA_TYPE"), columns.getString("TYPE_NAME"),
                    columns.getInt("COLUMN_SIZE"), columns.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                    "YES".equals(columns.getString("IS_AUTOINCREMENT")));
        }
    }

    private Map<String, List<String>> indexes(String table, boolean uniqueOnly) throws SQLException {
        var indexes = new LinkedHashMap<String, TreeMap<Integer, String>>();
        try (var rows = connection.getMetaData().getIndexInfo(null, "PUBLIC", table, uniqueOnly, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                if (name != null) indexes.computeIfAbsent(name, ignored -> new TreeMap<>())
                        .put(rows.getInt("ORDINAL_POSITION"), rows.getString("COLUMN_NAME"));
            }
        }
        var result = new LinkedHashMap<String, List<String>>();
        indexes.forEach((name, columns) -> result.put(name, List.copyOf(columns.values())));
        return result;
    }

    private List<List<ForeignKeyColumn>> foreignKeys(String table) throws SQLException {
        var keys = new HashMap<String, TreeMap<Integer, ForeignKeyColumn>>();
        try (var rows = connection.getMetaData().getImportedKeys(null, "PUBLIC", table)) {
            while (rows.next()) {
                var column = new ForeignKeyColumn(rows.getString("PKTABLE_NAME"),
                        rows.getString("FKCOLUMN_NAME"), rows.getString("PKCOLUMN_NAME"));
                keys.computeIfAbsent(rows.getString("FK_NAME"), ignored -> new TreeMap<>())
                        .put(rows.getInt("KEY_SEQ"), column);
            }
        }
        return keys.values().stream().map(columns -> List.copyOf(columns.values())).toList();
    }

    private record Column(int type, String typeName, int size, boolean nullable, boolean autoIncrement) {}
    private record ForeignKeyColumn(String targetTable, String sourceColumn, String targetColumn) {}
}

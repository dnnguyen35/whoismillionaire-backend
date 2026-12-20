package com.whoisthegambleking.backend.migration;

import com.github.f4b6a3.uuid.UuidCreator;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Actual V19 defaults, NULL-sensitive approval checks and old-version FKs require disposable SQL. */
class AdvisorContentMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-08T04:00:00.123456Z");
    private final UUID legacyPlayer = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID legacyVersion = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416156");
    private final UUID currentVersion = id();
    private final UUID approver = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:advisor-content-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("19").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("18").load().migrate();
        seedLegacy();
        if (!test.getTags().contains("upgradeV18")) flyway.migrate();
    }

    @AfterEach void dispose() throws Exception { if (connection != null) connection.close(); }

    private void seedLegacy() {
        jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,role,created_at,updated_at,password_changed_at)
                VALUES (?,'content-admin@example.test','fixture-hash','ADMIN',?,?,?)
                """, approver, NOW, NOW, NOW);
        jdbc.update("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Legacy player',?,?)", legacyPlayer, NOW, NOW);
        jdbc.update("INSERT INTO categories(id,code) VALUES (1,'FIXTURE')");
        jdbc.update("INSERT INTO subcategories(id,category_id,code) VALUES (1,1,'FIXTURE')");
        jdbc.update("INSERT INTO questions(id,source_id,status,current_version,created_at,updated_at) VALUES (1,'FIXTURE_1','ACTIVE',2,?,?)", NOW, NOW);
        for (UUID version : List.of(legacyVersion, currentVersion)) jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,1,?,1,1,1,1,'VN','Fixture question','A','B','C','D','A','Fixture explanation','fixture','aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',?)
                """, version, version.equals(legacyVersion) ? 1 : 2, NOW);
        UUID rule = id(); UUID game = id(); UUID answer = id();
        jdbc.update("""
                INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                    timed_allowed,untimed_allowed,default_timer_enabled,created_at) VALUES (?,1,10,120,TRUE,TRUE,TRUE,?)
                """, rule, NOW);
        for (int tier = 1; tier <= 3; tier++) jdbc.update(
                "INSERT INTO game_rule_tiers(id,rule_set_id,tier,question_count,answer_seconds) VALUES (?,?,?,?,30)", id(), rule, tier, tier == 1 ? 1 : 0);
        jdbc.update("INSERT INTO game_rule_levels(id,rule_set_id,question_number,score,guaranteed) VALUES (?,?,1,100,TRUE)", id(), rule);
        jdbc.update("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,create_request_id,active_player_id,created_at)
                VALUES (?,?,?,'CHALLENGE',?,?,?)
                """, game, legacyPlayer, rule, id(), legacyPlayer, NOW);
        jdbc.update("INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,1,1,?)", id(), game, legacyVersion);
        jdbc.update("""
                UPDATE game_sessions SET phase='QUESTION_ACTIVE',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=? WHERE id=?
                """, NOW, NOW.plusSeconds(10), NOW.plusSeconds(1), NOW.plusSeconds(31), game);
        jdbc.update("""
                INSERT INTO game_answers(id,session_id,question_number,selected_option,correct_option,outcome,timer_enabled,
                    answer_started_at,expires_at,answered_at,recorded_at,score,guaranteed_score,phase,won)
                VALUES (?,?,1,'A','A','CORRECT',TRUE,?,?,?,?,100,100,'FINISHED',TRUE)
                """, answer, game, NOW.plusSeconds(1), NOW.plusSeconds(31), NOW.plusSeconds(5), NOW.plusSeconds(5));
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',active_player_id=NULL,score=100,guaranteed_score=100,
                    last_answered_at=?,result='WON',finished_at=? WHERE id=?
                """, NOW.plusSeconds(5), NOW.plusSeconds(5), game);
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,selected_option,answer_id)
                VALUES (?,?,?,'SUBMIT_ANSWER',1,'FINISHED',?,?,?,?,?,'A',?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(1), NOW.plusSeconds(31), NOW.plusSeconds(5), answer);
        jdbc.update("INSERT INTO admin_audit_logs(id,actor_id,action,summary,created_at) VALUES (?,'fixture','FIXTURE','Legacy metadata',?)", id(), NOW);
    }

    private UUID advisor() {
        UUID id = id();
        jdbc.update("INSERT INTO advisors(id,display_name,created_at,updated_at) VALUES (?,'Fixture advisor',?,?)", id, NOW, NOW);
        return id;
    }

    private UUID response(UUID advisor, UUID version, String role, String option) {
        UUID id = id();
        jdbc.update("""
                INSERT INTO advisor_responses(id,advisor_id,question_version_id,role,suggested_option,content_text,created_at,updated_at)
                VALUES (?,?,?,?,?,'Fixture suggestion',?,?)
                """, id, advisor, version, role, option, NOW, NOW);
        return id;
    }

    private void approve(UUID response) {
        jdbc.update("UPDATE advisor_responses SET status='APPROVED',approved_by_account_id=?,approved_at=?,updated_at=?,revision=revision+1 WHERE id=?",
                approver, NOW.plusSeconds(1), NOW.plusSeconds(1), response);
    }

    @Test @Tag("fresh") void freshSchemaSeedsNoAdvisorsOrScriptsAndHasAbsoluteTimesAndBoundedLookupIndexes() throws Exception {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("19");
        for (String table : List.of("advisors", "advisor_responses", "questions", "game_sessions", "accounts")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        for (String column : List.of("CREATED_AT", "UPDATED_AT", "APPROVED_AT")) {
            try (var rows = connection.getMetaData().getColumns(null, "PUBLIC", "ADVISOR_RESPONSES", column)) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
            }
        }
        Map<String, TreeMap<Integer, String>> indexes = new LinkedHashMap<>();
        try (var rows = connection.getMetaData().getIndexInfo(null, "PUBLIC", "ADVISOR_RESPONSES", false, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                if (name != null) indexes.computeIfAbsent(name, ignored -> new TreeMap<>())
                        .put(rows.getInt("ORDINAL_POSITION"), rows.getString("COLUMN_NAME"));
            }
        }
        assertThat(List.copyOf(indexes.get("IDX_ADVISOR_RESPONSES_LOOKUP").values()))
                .containsExactly("QUESTION_VERSION_ID", "ROLE", "SUGGESTED_OPTION", "STATUS", "ADVISOR_ID", "ID");
        assertThat(List.copyOf(indexes.get("IDX_ADVISOR_RESPONSES_ADVISOR").values())).containsExactly("ADVISOR_ID", "CREATED_AT", "ID");
        flyway.validate();
    }

    @Test @Tag("upgradeV18") void populatedUpgradePreservesEveryOldRowUuidAndChecksumAndRepeatsWithoutChanges() throws Exception {
        var before = snapshot(); var history = history();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = snapshot();
        assertThat(after.remove("ADVISORS")).isEmpty(); assertThat(after.remove("ADVISOR_RESPONSES")).isEmpty();
        assertThat(after).isEqualTo(before);
        assertThat(history()).hasSize(history.size() + 1).containsAll(history);
        assertThat(jdbc.queryForObject("SELECT id FROM players WHERE id=?", UUID.class, legacyPlayer).version()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT id FROM question_versions WHERE id=?", UUID.class, legacyVersion).version()).isEqualTo(4);
        var migrated = snapshot(); var migratedHistory = history();
        assertThat(flyway.migrate().migrationsExecuted).isZero(); assertThat(snapshot()).isEqualTo(migrated);
        assertThat(history()).isEqualTo(migratedHistory); flyway.validate();
    }

    @Test void draftDefaultsBindExactHistoricalVersionOptionAndRoleAndAllowSeparateContentRevisions() throws Exception {
        var before = snapshot(); UUID advisor = advisor();
        UUID old = response(advisor, legacyVersion, "PHONE_A_FRIEND", "B"); // Wrong suggestions are intentionally supported.
        response(advisor, legacyVersion, "PHONE_A_FRIEND", "B");
        response(advisor, currentVersion, "ASK_EXPERTS", "A");
        var row = jdbc.queryForMap("SELECT * FROM advisor_responses WHERE id=?", old);
        assertThat(row.get("QUESTION_VERSION_ID")).isEqualTo(legacyVersion);
        assertThat(row.get("SUGGESTED_OPTION")).isEqualTo("B"); assertThat(row.get("STATUS")).isEqualTo("DRAFT");
        assertThat(row.get("APPROVED_AT")).isNull(); assertThat(row.get("APPROVED_BY_ACCOUNT_ID")).isNull();
        assertThat(jdbc.queryForObject("SELECT enabled FROM advisors WHERE id=?", Boolean.class, advisor)).isTrue();
        approve(old);
        jdbc.update("UPDATE advisor_responses SET status='DISABLED',updated_at=?,revision=revision+1 WHERE id=?", NOW.plusSeconds(2), old);
        row = jdbc.queryForMap("SELECT * FROM advisor_responses WHERE id=?", old);
        assertThat(row.get("APPROVED_BY_ACCOUNT_ID")).isEqualTo(approver);
        assertThat(row.get("APPROVED_AT")).isEqualTo(NOW.plusSeconds(1));
        assertThat(row.get("CONTENT_TEXT")).isEqualTo("Fixture suggestion");
        var after = snapshot(); after.remove("ADVISORS"); after.remove("ADVISOR_RESPONSES");
        before.remove("ADVISORS"); before.remove("ADVISOR_RESPONSES"); assertThat(after).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"display_name=' '", "display_name=NULL", "display_name=REPEAT('x',101)",
            "revision=-1", "updated_at=created_at - INTERVAL '1' SECOND"})
    void invalidAdvisorMetadataCannotOverwriteRows(String change) throws Exception {
        UUID advisor = advisor(); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE advisors SET " + change + " WHERE id=?", advisor))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"role='OTHER'", "suggested_option='E'", "content_text=' '",
            "content_text=REPEAT('x',4001)", "revision=-1", "status='APPROVED'", "status='UNKNOWN'",
            "approved_at=created_at", "approved_by_account_id=(SELECT id FROM accounts WHERE email='content-admin@example.test')"})
    void invalidDraftOrPartialApprovalCannotOverwriteRows(String change) throws Exception {
        UUID response = response(advisor(), legacyVersion, "PHONE_A_FRIEND", "B"); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE advisor_responses SET " + change + " WHERE id=?", response))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void requiredBindingsAndForeignReferencesCannotBeMissingOrRepointedToUnknownRows() throws Exception {
        UUID response = response(advisor(), currentVersion, "ASK_EXPERTS", "A"); var before = snapshot();
        for (String column : List.of("advisor_id", "question_version_id", "role", "suggested_option", "content_text", "status")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE advisor_responses SET " + column + "=NULL WHERE id=?", response))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        for (String column : List.of("advisor_id", "question_version_id")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE advisor_responses SET " + column + "=? WHERE id=?", id(), response))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"approved_at=NULL", "approved_by_account_id=NULL",
            "approved_by_account_id='00000000-0000-0000-0000-000000000099'", "approved_at=created_at - INTERVAL '1' SECOND",
            "updated_at=created_at", "status='DRAFT'"})
    void approvedMetadataCannotBePartialBackdatedOrDetachedFromItsAccount(String change) throws Exception {
        UUID response = response(advisor(), legacyVersion, "ASK_EXPERTS", "D"); approve(response); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE advisor_responses SET " + change + " WHERE id=?", response))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void responseReferencesPreventDeletingItsAdvisorHistoricalVersionAndApprover() throws Exception {
        UUID advisor = advisor(); UUID response = response(advisor, currentVersion, "PHONE_A_FRIEND", "C"); approve(response);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM advisors WHERE id=?", advisor)).isInstanceOf(DataIntegrityViolationException.class);
        // Current version is not referenced by the legacy game's selected question: this exercises the new FK alone.
        assertThatThrownBy(() -> jdbc.update("DELETE FROM question_versions WHERE id=?", currentVersion)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM accounts WHERE id=?", approver)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void rejectedApprovalRollsBackNewCharacterAndDraftWithoutTouchingLegacyHistory() throws Exception {
        var before = snapshot(); connection.setAutoCommit(false);
        try {
            UUID response = response(advisor(), legacyVersion, "PHONE_A_FRIEND", "A");
            assertThatThrownBy(() -> jdbc.update("UPDATE advisor_responses SET status='APPROVED' WHERE id=?", response))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally { connection.rollback(); connection.setAutoCommit(true); }
        assertThat(snapshot()).isEqualTo(before);
    }

    private List<Map<String, Object>> history() {
        return jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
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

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

/** Actual V20 defaults, historical limits and NULL-sensitive FKs/review checks need disposable SQL. */
class AudioAssetMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-08T04:00:00.123456Z");
    private static final long DEFAULT_LIMIT = 20 * 1024 * 1024;
    private final UUID legacyPlayer = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private final UUID legacyVersion = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416156");
    private final UUID legacyAdvisor = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416157");
    private final UUID legacyResponse = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416158");
    private final UUID currentVersion = id();
    private final UUID currentResponse = id();
    private final UUID approver = id();
    private final UUID creator = id();
    private final UUID updater = id();
    private final UUID uploader = id();
    private final UUID reviewer = id();
    private Connection connection;
    private JdbcTemplate jdbc;
    private Flyway flyway;

    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @BeforeEach
    void disposableDatabase(TestInfo test) throws Exception {
        String url = "jdbc:h2:mem:audio-asset-migration-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        flyway = Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).validateOnMigrate(true).target("20").load();
        if (test.getTags().contains("fresh")) { flyway.migrate(); return; }
        Flyway.configure().configuration(flyway.getConfiguration()).target("19").load().migrate();
        seedLegacy();
        if (!test.getTags().contains("upgradeV19")) flyway.migrate();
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
        jdbc.update("INSERT INTO advisors(id,display_name,created_at,updated_at) VALUES (?,'Legacy character',?,?)", legacyAdvisor, NOW, NOW);
        jdbc.update("""
                INSERT INTO advisor_responses(id,advisor_id,question_version_id,role,suggested_option,content_text,status,
                    approved_by_account_id,approved_at,created_at,updated_at)
                VALUES (?,?,?,'PHONE_A_FRIEND','B','Legacy reviewed wrong suggestion','APPROVED',?,?,?,?)
                """, legacyResponse, legacyAdvisor, legacyVersion, approver, NOW.plusSeconds(1), NOW, NOW.plusSeconds(1));
        jdbc.update("""
                INSERT INTO advisor_responses(id,advisor_id,question_version_id,role,suggested_option,content_text,created_at,updated_at)
                VALUES (?,?,?,'ASK_EXPERTS','D','Current draft suggestion',?,?)
                """, currentResponse, legacyAdvisor, currentVersion, NOW, NOW);
        for (var actor : Map.of(creator, "creator", updater, "updater", uploader, "uploader", reviewer, "reviewer").entrySet()) {
            jdbc.update("""
                    INSERT INTO accounts(id,email,password_hash,role,created_at,updated_at,password_changed_at)
                    VALUES (?,?,'fixture-hash','ADMIN',?,?,?)
                    """, actor.getKey(), actor.getValue() + "@audio.example.test", NOW, NOW, NOW);
        }
    }


    private UUID policy() {
        UUID id = id();
        jdbc.update("""
                INSERT INTO audio_upload_policies(id,created_by_account_id,updated_by_account_id,created_at,updated_at)
                VALUES (?,?,?,?,?)
                """, id, creator, updater, NOW, NOW);
        return id;
    }

    private UUID asset(UUID policy, UUID response, long size, long acceptedLimit, long duration) {
        UUID id = id();
        jdbc.update("""
                INSERT INTO audio_assets(id,advisor_response_id,upload_policy_id,storage_key,content_type,
                    byte_size,accepted_max_bytes,duration_millis,content_sha256,uploaded_by_account_id,created_at,updated_at)
                VALUES (?,?,?,?,'audio/mpeg',?,?,?, ?,?,?,?)
                """, id, response, policy, id + ".mp3", size, acceptedLimit, duration, "a".repeat(64), uploader, NOW, NOW);
        return id;
    }

    private void approve(UUID asset) {
        jdbc.update("UPDATE audio_assets SET status='APPROVED',approved_by_account_id=?,approved_at=?,updated_at=?,revision=revision+1 WHERE id=?",
                reviewer, NOW.plusSeconds(1), NOW.plusSeconds(1), asset);
    }

    @Test @Tag("fresh")
    void freshSchemaIsEmptyWithAbsoluteTimesAndResponseLookupIndexes() throws Exception {
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("20");
        for (String table : List.of("audio_upload_policies", "audio_assets", "advisor_responses", "advisors", "accounts")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        for (String table : List.of("AUDIO_UPLOAD_POLICIES", "AUDIO_ASSETS")) {
            for (String column : List.of("CREATED_AT", "UPDATED_AT")) assertAbsoluteTime(table, column);
        }
        assertAbsoluteTime("AUDIO_ASSETS", "APPROVED_AT");
        Map<String, TreeMap<Integer, String>> indexes = new LinkedHashMap<>();
        try (var rows = connection.getMetaData().getIndexInfo(null, "PUBLIC", "AUDIO_ASSETS", false, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                if (name != null) indexes.computeIfAbsent(name, ignored -> new TreeMap<>())
                        .put(rows.getInt("ORDINAL_POSITION"), rows.getString("COLUMN_NAME"));
            }
        }
        assertThat(List.copyOf(indexes.get("IDX_AUDIO_ASSETS_RESPONSE_CREATED").values()))
                .containsExactly("ADVISOR_RESPONSE_ID", "CREATED_AT", "ID");
        assertThat(List.copyOf(indexes.get("IDX_AUDIO_ASSETS_LOOKUP").values()))
                .containsExactly("ADVISOR_RESPONSE_ID", "STATUS", "ID");
        flyway.validate();
    }

    private void assertAbsoluteTime(String table, String column) throws Exception {
        try (var rows = connection.getMetaData().getColumns(null, "PUBLIC", table, column)) {
            assertThat(rows.next()).isTrue(); assertThat(rows.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
        }
    }

    @Test @Tag("upgradeV19")
    void populatedUpgradePreservesReviewedContentGameHistoryUuidV4AndEveryOldChecksum() throws Exception {
        var before = snapshot(); var oldHistory = history();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        var after = snapshot();
        assertThat(after.remove("AUDIO_UPLOAD_POLICIES")).isEmpty(); assertThat(after.remove("AUDIO_ASSETS")).isEmpty();
        assertThat(after).isEqualTo(before);
        assertThat(history()).hasSize(oldHistory.size() + 1).containsAll(oldHistory);
        for (var row : Map.of("players", legacyPlayer, "question_versions", legacyVersion,
                "advisors", legacyAdvisor, "advisor_responses", legacyResponse).entrySet()) {
            assertThat(jdbc.queryForObject("SELECT id FROM " + row.getKey() + " WHERE id=?", UUID.class, row.getValue()).version()).isEqualTo(4);
        }
        var migrated = snapshot(); var migratedHistory = history();
        assertThat(flyway.migrate().migrationsExecuted).isZero(); assertThat(snapshot()).isEqualTo(migrated);
        assertThat(history()).isEqualTo(migratedHistory); flyway.validate();
    }

    @Test
    void defaultPolicyAndDraftAudioBindExactResponseAndDoNotSeedApproval() throws Exception {
        var before = snapshot(); UUID policy = policy();
        UUID old = asset(policy, legacyResponse, DEFAULT_LIMIT, DEFAULT_LIMIT, 120001);
        UUID replacement = asset(policy, legacyResponse, 1, DEFAULT_LIMIT, 1);
        UUID current = asset(policy, currentResponse, 1, DEFAULT_LIMIT, 3600000);
        var settings = jdbc.queryForMap("SELECT * FROM audio_upload_policies WHERE id=?", policy);
        assertThat(settings.get("POLICY_KEY")).isEqualTo("AUDIO_UPLOAD");
        assertThat(settings.get("MAX_UPLOAD_BYTES")).isEqualTo(DEFAULT_LIMIT);
        assertThat(settings.get("REVISION")).isEqualTo(0L);
        var row = jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?", old);
        assertThat(row.get("ADVISOR_RESPONSE_ID")).isEqualTo(legacyResponse);
        assertThat(row.get("UPLOAD_POLICY_ID")).isEqualTo(policy);
        assertThat(row.get("STORAGE_KEY")).isEqualTo(old + ".mp3");
        assertThat(row.get("CONTENT_TYPE")).isEqualTo("audio/mpeg");
        assertThat(row.get("BYTE_SIZE")).isEqualTo(DEFAULT_LIMIT);
        assertThat(row.get("ACCEPTED_MAX_BYTES")).isEqualTo(DEFAULT_LIMIT);
        assertThat(row.get("DURATION_MILLIS")).isEqualTo(120001L);
        assertThat(row.get("CONTENT_SHA256")).isEqualTo("a".repeat(64));
        assertThat(row.get("UPLOADED_BY_ACCOUNT_ID")).isEqualTo(uploader);
        assertThat(row.get("STATUS")).isEqualTo("DRAFT");
        assertThat(row.get("APPROVED_AT")).isNull(); assertThat(row.get("APPROVED_BY_ACCOUNT_ID")).isNull();
        assertThat(row.get("REVISION")).isEqualTo(0L);
        assertThat(replacement).isNotEqualTo(old).isNotEqualTo(current);
        var after = snapshot(); after.remove("AUDIO_ASSETS"); after.remove("AUDIO_UPLOAD_POLICIES");
        before.remove("AUDIO_ASSETS"); before.remove("AUDIO_UPLOAD_POLICIES"); assertThat(after).isEqualTo(before);
    }

    @Test
    void loweredPolicyKeepsHistorical15MbAssetAndRaisedPolicyAllowsMoreThan20MbWithoutDurationCap() throws Exception {
        UUID policy = policy(); UUID original = asset(policy, legacyResponse, 15 * 1024 * 1024, DEFAULT_LIMIT, 600001);
        var originalRow = jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?", original);
        jdbc.update("UPDATE audio_upload_policies SET max_upload_bytes=?,updated_at=?,revision=revision+1 WHERE id=?",
                10 * 1024 * 1024, NOW.plusSeconds(1), policy);
        assertThat(jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?", original)).isEqualTo(originalRow);
        asset(policy, legacyResponse, 10 * 1024 * 1024, 10 * 1024 * 1024, Long.MAX_VALUE);
        jdbc.update("UPDATE audio_upload_policies SET max_upload_bytes=?,updated_at=?,revision=revision+1 WHERE id=?",
                40 * 1024 * 1024, NOW.plusSeconds(2), policy);
        UUID large = asset(policy, currentResponse, 30 * 1024 * 1024, 40 * 1024 * 1024, 7200000);
        assertThat(jdbc.queryForObject("SELECT byte_size FROM audio_assets WHERE id=?", Long.class, large)).isEqualTo(30L * 1024 * 1024);
        assertThat(jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?", original)).isEqualTo(originalRow);
        // This is metadata-only: future services enforce the server ceiling and the current locked policy.
    }

    @ParameterizedTest
    @ValueSource(strings = {"policy_key='OTHER'", "max_upload_bytes=0", "max_upload_bytes=-1", "revision=-1",
            "updated_at=created_at - INTERVAL '1' SECOND"})
    void invalidPolicyCannotOverwriteCurrentSetting(String change) throws Exception {
        UUID policy = policy(); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_policies SET " + change + " WHERE id=?", policy))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void singletonAndRequiredPolicyFieldsRejectMissingOrUnknownAccounts() throws Exception {
        UUID policy = policy(); var before = snapshot();
        assertThatThrownBy(this::policy).isInstanceOf(DataIntegrityViolationException.class);
        for (String column : List.of("policy_key", "max_upload_bytes", "created_by_account_id", "updated_by_account_id", "created_at", "updated_at", "revision")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_policies SET " + column + "=NULL WHERE id=?", policy))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        for (String column : List.of("created_by_account_id", "updated_by_account_id")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_upload_policies SET " + column + "=? WHERE id=?", id(), policy))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"storage_key='../escape.mp3'", "storage_key='00000000-0000-0000-0000-000000000001.mp3'",
            "content_type='audio/wav'", "byte_size=0", "byte_size=-1", "byte_size=accepted_max_bytes+1", "accepted_max_bytes=0",
            "duration_millis=0", "duration_millis=-1", "content_sha256='short'", "content_sha256=REPEAT('A',64)",
            "revision=-1", "status='UNKNOWN'", "status='APPROVED'", "approved_at=created_at",
            "updated_at=created_at - INTERVAL '1' SECOND"})
    void invalidAssetMetadataCannotOverwriteDraft(String change) throws Exception {
        UUID asset = asset(policy(), legacyResponse, 1, DEFAULT_LIMIT, 1); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE audio_assets SET " + change + " WHERE id=?", asset))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void allRequiredAudioFieldsAndBindingReferencesMustExist() throws Exception {
        UUID asset = asset(policy(), legacyResponse, 1, DEFAULT_LIMIT, 1); var before = snapshot();
        for (String column : List.of("advisor_response_id", "upload_policy_id", "storage_key", "content_type", "byte_size", "accepted_max_bytes",
                "duration_millis", "content_sha256", "uploaded_by_account_id", "status", "created_at", "updated_at", "revision")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_assets SET " + column + "=NULL WHERE id=?", asset))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        for (String column : List.of("advisor_response_id", "upload_policy_id", "uploaded_by_account_id")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_assets SET " + column + "=? WHERE id=?", id(), asset))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void explicitApprovalThenDisableKeepsOriginalReviewAndBytes() throws Exception {
        UUID asset = asset(policy(), legacyResponse, 1, DEFAULT_LIMIT, 1); approve(asset);
        jdbc.update("UPDATE audio_assets SET status='DISABLED',updated_at=?,revision=revision+1 WHERE id=?", NOW.plusSeconds(2), asset);
        var row = jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?", asset);
        assertThat(row.get("APPROVED_BY_ACCOUNT_ID")).isEqualTo(reviewer);
        assertThat(row.get("APPROVED_AT")).isEqualTo(NOW.plusSeconds(1));
        assertThat(row.get("CONTENT_SHA256")).isEqualTo("a".repeat(64));
        assertThat(row.get("STATUS")).isEqualTo("DISABLED");
        UUID unreviewed = asset(jdbc.queryForObject("SELECT id FROM audio_upload_policies", UUID.class), currentResponse, 1, DEFAULT_LIMIT, 1);
        jdbc.update("UPDATE audio_assets SET status='DISABLED' WHERE id=?", unreviewed);
        assertThat(jdbc.queryForMap("SELECT approved_at,approved_by_account_id FROM audio_assets WHERE id=?", unreviewed))
                .allSatisfy((key, value) -> assertThat(value).isNull());
    }

    @ParameterizedTest
    @ValueSource(strings = {"approved_by_account_id=NULL", "approved_at=NULL", "approved_by_account_id='00000000-0000-0000-0000-000000000099'",
            "approved_at=created_at - INTERVAL '1' SECOND", "updated_at=created_at", "status='DRAFT'"})
    void invalidReviewMetadataCannotDamageApprovedAsset(String change) throws Exception {
        UUID asset = asset(policy(), legacyResponse, 1, DEFAULT_LIMIT, 1); approve(asset); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE audio_assets SET " + change + " WHERE id=?", asset))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void isolatedReferencesPreventResponsePolicyUploaderReviewerAndPolicyActorDeletion() throws Exception {
        UUID policy = policy(); UUID asset = asset(policy, currentResponse, 1, DEFAULT_LIMIT, 1); approve(asset); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM advisor_responses WHERE id=?", currentResponse)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", policy)).isInstanceOf(DataIntegrityViolationException.class);
        for (UUID account : List.of(creator, updater, uploader, reviewer)) {
            assertThatThrownBy(() -> jdbc.update("DELETE FROM accounts WHERE id=?", account)).isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void rejectedAudioWriteRollsBackNewPolicyAndAssetWithoutTouchingV19History() throws Exception {
        var before = snapshot(); connection.setAutoCommit(false);
        try {
            UUID asset = asset(policy(), legacyResponse, 1, DEFAULT_LIMIT, 1);
            assertThatThrownBy(() -> jdbc.update("UPDATE audio_assets SET byte_size=accepted_max_bytes+1 WHERE id=?", asset))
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

package com.whoisthegambleking.backend.support;

import com.github.f4b6a3.uuid.UuidCreator;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Owned JDBC fixtures shared by V21 upgrade and ORM checks; no cloud or application bootstrap. */
public class AudioUploadTicketFixtures {
    public static final String ENDPOINT = "https://fixture.r2.cloudflarestorage.com";
    public static final String BUCKET = "private-fixture";
    public final Instant now;
    public final UUID owner;
    public final UUID otherOwner;
    public final UUID family;
    public final UUID otherFamily;
    public final UUID response;
    public final UUID otherResponse;
    public final UUID policy;
    public final UUID legacyAsset = UUID.fromString("db86fca9-cedb-4495-987b-0d0386101362");
    private final UUID player;
    private final UUID otherPlayer;
    private final UUID oldVersion;
    private final UUID currentVersion;
    private final UUID advisor;
    private final JdbcTemplate jdbc;
    private Long category;
    private Long subcategory;
    private Long question;

    public AudioUploadTicketFixtures(JdbcTemplate jdbc, Instant now) {
        this.jdbc = jdbc; this.now = now;
        owner = id(); otherOwner = id(); family = id(); otherFamily = id();
        response = id(); otherResponse = id(); policy = id(); player = id(); otherPlayer = id();
        oldVersion = id(); currentVersion = id(); advisor = id();
    }

    public UUID id() { return UuidCreator.getTimeOrderedEpoch(now); }

    public void seedV20() {
        for (UUID account : List.of(owner, otherOwner)) jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,role,created_at,updated_at,password_changed_at)
                VALUES (?,?,'fixture-hash','ADMIN',?,?,?)
                """, account, account + "@audio.test", now, now, now);
        for (var link : Map.of(player, owner, otherPlayer, otherOwner).entrySet()) jdbc.update(
                "INSERT INTO players(id,account_id,nickname,created_at,updated_at) VALUES (?,?,'Fixture player',?,?)",
                link.getKey(), link.getValue(), now, now);
        for (var link : Map.of(family, player, otherFamily, otherPlayer).entrySet()) jdbc.update(
                "INSERT INTO auth_sessions(id,player_id,principal_type,created_at,expires_at) VALUES (?,?,'ACCOUNT',?,?)",
                link.getKey(), link.getValue(), now, now.plusSeconds(3600));
        jdbc.update("INSERT INTO categories(code) VALUES ('F30_3B')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F30_3B'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'F30_3B')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F30_3B','ACTIVE',2,?,?)", now, now);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F30_3B'", Long.class);
        for (UUID version : List.of(oldVersion, currentVersion)) jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,1,?,?,'VN','Saved question','A','B','C','D','A','Explanation','f30_3b',?,?)
                """, version, question, version.equals(oldVersion) ? 1 : 2, category, subcategory, "a".repeat(64), now);
        jdbc.update("INSERT INTO advisors(id,display_name,created_at,updated_at) VALUES (?,'Fixture advisor',?,?)", advisor, now, now);
        for (var link : Map.of(response, oldVersion, otherResponse, currentVersion).entrySet()) jdbc.update("""
                INSERT INTO advisor_responses(id,advisor_id,question_version_id,role,suggested_option,content_text,created_at,updated_at)
                VALUES (?,?,?,'PHONE_A_FRIEND','B','Saved advice',?,?)
                """, link.getKey(), advisor, link.getValue(), now, now);
        jdbc.update("""
                INSERT INTO audio_upload_policies(id,created_by_account_id,updated_by_account_id,created_at,updated_at)
                VALUES (?,?,?,?,?)
                """, policy, owner, owner, now, now);
        asset(legacyAsset, owner, response);
    }

    public UUID asset(UUID id, UUID uploader, UUID responseId) {
        jdbc.update("""
                INSERT INTO audio_assets(id,advisor_response_id,upload_policy_id,storage_key,content_type,byte_size,
                    accepted_max_bytes,duration_millis,content_sha256,uploaded_by_account_id,created_at,updated_at)
                VALUES (?,?,?,?,'audio/mpeg',1024,20971520,12345,?,?,?,?)
                """, id, responseId, policy, id + ".mp3", "c".repeat(64), uploader, now, now);
        return id;
    }

    public UUID ticket(UUID request, UUID uploader, UUID familyId, UUID responseId) {
        UUID id = id();
        jdbc.update("""
                INSERT INTO audio_upload_tickets(id,uploaded_by_account_id,auth_session_id,advisor_response_id,request_id,
                    endpoint,bucket,staging_key,created_at,expires_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, id, uploader, familyId, responseId, request, ENDPOINT, BUCKET, "staging/" + id + ".mp3", now, now.plusSeconds(60));
        return id;
    }

    public void location(UUID assetId) {
        jdbc.update("INSERT INTO audio_asset_locations(id,provider,endpoint,bucket,created_at) VALUES (?,'R2',?,?,?)",
                assetId, ENDPOINT, BUCKET, now);
    }

    public Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        var tables = jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME <> 'flyway_schema_history' ORDER BY TABLE_NAME", String.class);
        for (String table : tables) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + (table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : "id")));
        return result;
    }

    public List<Map<String, Object>> history() {
        return jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
    }

    public void removeOwned() {
        jdbc.update("DELETE FROM audio_upload_tickets WHERE uploaded_by_account_id IN (?,?)", owner, otherOwner);
        jdbc.update("DELETE FROM audio_asset_locations WHERE id IN (SELECT id FROM audio_assets WHERE uploaded_by_account_id IN (?,?))", owner, otherOwner);
        jdbc.update("DELETE FROM audio_assets WHERE uploaded_by_account_id IN (?,?)", owner, otherOwner);
        jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", policy);
        jdbc.update("DELETE FROM advisor_responses WHERE advisor_id=?", advisor);
        jdbc.update("DELETE FROM advisors WHERE id=?", advisor);
        if (question != null) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != null) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != null) jdbc.update("DELETE FROM categories WHERE id=?", category);
        jdbc.update("DELETE FROM auth_sessions WHERE id IN (?,?)", family, otherFamily);
        jdbc.update("DELETE FROM players WHERE id IN (?,?)", player, otherPlayer);
        jdbc.update("DELETE FROM accounts WHERE id IN (?,?)", owner, otherOwner);
    }
}

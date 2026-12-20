package com.whoisthegambleking.backend.migration;

import com.github.f4b6a3.uuid.UuidCreator;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.DriverManager;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Populated upgrade, unchanged legacy receipts and Flyway repeat require an isolated real SQL boundary. */
class ExpertPanelMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-10T04:00:00.123456Z");
    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @Test void populatedV25UpgradePreservesAllLegacyCommandShapesAndChecksumsThenRepeatsWithoutWrites() throws Exception {
        String url = "jdbc:h2:mem:expert-migration-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            var legacy = Flyway.configure().dataSource(url, "sa", "")
                    .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                    .target("25").cleanDisabled(true).load();
            legacy.migrate();
            seed(jdbc);
            var before = snapshot(jdbc);
            var history = history(jdbc);
            var current = Flyway.configure().configuration(legacy.getConfiguration()).target("26").load();
            assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
            var after = snapshot(jdbc);
            assertThat(after.remove("GAME_EXPERT_PANEL_USES")).isEmpty();
            var receipts = after.get("GAME_PRESENTATION_COMMANDS");
            for (var receipt : receipts) assertThat(receipt.remove("EXPERT_PANEL_ID")).isNull();
            assertThat(after).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT id FROM game_sessions WHERE timer_enabled=TRUE", UUID.class).version()).isEqualTo(4);
            assertThat(history(jdbc)).hasSize(history.size() + 1).containsAll(history);
            assertThat(jdbc.queryForObject("SELECT id FROM game_fifty_fifty_uses", UUID.class).version()).isEqualTo(4);
            try (var columns = connection.getMetaData().getColumns(null, "PUBLIC", "GAME_EXPERT_PANEL_USES", "USED_AT")) {
                assertThat(columns.next()).isTrue();
                assertThat(columns.getInt("DATA_TYPE")).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
            }
            var migrated = snapshot(jdbc); var migratedHistory = history(jdbc);
            assertThat(current.migrate().migrationsExecuted).isZero();
            assertThat(snapshot(jdbc)).isEqualTo(migrated);
            assertThat(history(jdbc)).isEqualTo(migratedHistory);
            current.validate();
        }
    }

    private void seed(JdbcTemplate jdbc) {
        UUID rule = id(); UUID version = id();
        UUID game = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
        UUID player = id(); UUID other = id(); UUID untimed = id();
        for (UUID owner : List.of(player, other)) jdbc.update(
                "INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Legacy player',?,?)", owner, NOW, NOW);
        jdbc.update("""
                INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                    timed_allowed,untimed_allowed,default_timer_enabled,created_at)
                VALUES (?,2,10,120,TRUE,TRUE,TRUE,?)
                """, rule, NOW);
        jdbc.update("INSERT INTO categories(id,code) VALUES (1,'F32_MIGRATION')");
        jdbc.update("INSERT INTO subcategories(id,category_id,code) VALUES (1,1,'FIXTURE')");
        jdbc.update("INSERT INTO questions(id,source_id,status,current_version,created_at,updated_at) VALUES (1,'F32_LEGACY','ACTIVE',1,?,?)", NOW, NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,1,1,1,1,1,1,'VN','Legacy question','A','B','C','D','B','Legacy explanation','legacy_fifty',?,?)
                """, version, "a".repeat(64), NOW);
        jdbc.update("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,created_at)
                VALUES (?,?,?,'CHALLENGE',TRUE,?,?)
                """, game, player, rule, id(), NOW);
        jdbc.update("""
                INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id)
                VALUES (?,?,1,1,?)
                """, id(), game, version);
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=?,score=100,
                    last_answered_at=?,inactivity_expires_at=?,result='STOPPED',finished_at=? WHERE id=?
                """, NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(32),
                NOW.plusSeconds(5), NOW.plusSeconds(125), NOW.plusSeconds(20), game);
        UUID fifty = UUID.fromString("9d97c7a4-cac7-4d55-a572-5c8969f83c45");
        jdbc.update("""
                INSERT INTO game_fifty_fifty_uses(id,session_id,question_number,question_version_id,timer_enabled,
                    eliminated_option_one,eliminated_option_two,used_at)
                VALUES (?,?,1,?,TRUE,'A','D',?)
                """, fifty, game, version, NOW.plusSeconds(3));
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,timer_enabled,fifty_fifty_id)
                VALUES (?,?,?,'FIFTY_FIFTY',1,'QUESTION_ACTIVE',?,?,?,?,?,TRUE,?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(32), NOW.plusSeconds(3), fifty);
        UUID audience = id();
        jdbc.update("""
                INSERT INTO game_audience_uses(id,session_id,question_number,question_version_id,timer_enabled,
                    correct_option,percentage_a,percentage_b,percentage_c,percentage_d,
                    fifty_fifty_id,eliminated_option_one,eliminated_option_two,used_at)
                VALUES (?,?,1,?,TRUE,'B',0,60,40,0,?,'A','D',?)
                """, audience, game, version, fifty, NOW.plusSeconds(4));
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,timer_enabled,audience_id)
                VALUES (?,?,?,'ASK_AUDIENCE',1,'QUESTION_ACTIVE',?,?,?,?,?,TRUE,?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(32), NOW.plusSeconds(4), audience);
        UUID admin = id(); UUID advisor = id(); UUID response = id(); UUID phone = id();
        jdbc.update("INSERT INTO accounts(id,email,password_hash,role,created_at,updated_at,password_changed_at) VALUES (?,'expert-migration@example.test','fixture','ADMIN',?,?,?)", admin, NOW, NOW, NOW);
        jdbc.update("INSERT INTO advisors(id,display_name,created_at,updated_at) VALUES (?,'Legacy advisor',?,?)", advisor, NOW, NOW);
        jdbc.update("""
                INSERT INTO advisor_responses(id,advisor_id,question_version_id,role,suggested_option,content_text,status,
                    approved_by_account_id,approved_at,created_at,updated_at)
                VALUES (?,?,?,'PHONE_A_FRIEND','A','Legacy advice','APPROVED',?,?,?,?)
                """, response, advisor, version, admin, NOW, NOW, NOW);
        jdbc.update("""
                INSERT INTO game_phone_friend_uses(id,session_id,question_number,question_version_id,timer_enabled,
                    advisor_id,response_id,role,suggested_option,used_at)
                VALUES (?,?,1,?,TRUE,?,?,'PHONE_A_FRIEND','A',?)
                """, phone, game, version, advisor, response, NOW.plusSeconds(4));
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,timer_enabled,phone_friend_id)
                VALUES (?,?,?,'PHONE_A_FRIEND',1,'QUESTION_ACTIVE',?,?,?,?,?,TRUE,?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(62), NOW.plusSeconds(4), phone);
        UUID answer = id();
        jdbc.update("""
                INSERT INTO game_answers(id,session_id,question_number,selected_option,correct_option,outcome,
                    timer_enabled,answer_started_at,expires_at,answered_at,recorded_at,score,guaranteed_score,phase,won)
                VALUES (?,?,1,'B','B','CORRECT',TRUE,?,?,?, ?,100,0,'BETWEEN_QUESTIONS',FALSE)
                """, answer, game, NOW.plusSeconds(2), NOW.plusSeconds(32), NOW.plusSeconds(5), NOW.plusSeconds(5));
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,recorded_at)
                VALUES (?,?,?,'OPEN_QUESTION',1,'PRESENTING',?,?,?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW);
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at)
                VALUES (?,?,?,'START_ANSWERING',1,'QUESTION_ACTIVE',?,?,?,?,?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(32), NOW.plusSeconds(2));
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,selected_option,answer_id)
                VALUES (?,?,?,'SUBMIT_ANSWER',1,'BETWEEN_QUESTIONS',?,?,?,?,?,'B',?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(32), NOW.plusSeconds(5), answer);
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at,exit_from_phase,
                    timer_enabled,score,guaranteed_score,last_answered_at,inactivity_expires_at,result,finished_at)
                VALUES (?,?,?,'STOP',1,'FINISHED',?,?,?,?,?,'BETWEEN_QUESTIONS',TRUE,100,0,?,?,'STOPPED',?)
                """, id(), game, id(), NOW, NOW.plusSeconds(10), NOW.plusSeconds(2), NOW.plusSeconds(32),
                NOW.plusSeconds(20), NOW.plusSeconds(5), NOW.plusSeconds(125), NOW.plusSeconds(20));
        jdbc.update("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,created_at,
                    phase,result,finished_at)
                VALUES (?,?,?,'CHALLENGE',FALSE,?,?,'FINISHED','ABANDONED',?)
                """, untimed, other, rule, id(), NOW, NOW.plusSeconds(1));
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,phase,recorded_at,
                    exit_from_phase,timer_enabled,score,guaranteed_score,result,finished_at)
                VALUES (?,?,?,'ABANDON','FINISHED',?,'CREATED',FALSE,0,0,'ABANDONED',?)
                """, id(), untimed, id(), NOW.plusSeconds(1), NOW.plusSeconds(1));
    }

    private List<Map<String, Object>> history(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
    }

    private Map<String, List<Map<String, Object>>> snapshot(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        var tables = jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME <> 'flyway_schema_history' ORDER BY TABLE_NAME", String.class);
        for (String table : tables) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " +
                (table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : "id")));
        return result;
    }
}

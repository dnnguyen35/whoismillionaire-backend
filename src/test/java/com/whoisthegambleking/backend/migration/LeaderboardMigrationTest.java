package com.whoisthegambleking.backend.migration;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.repository.LeaderboardRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Real index DDL and populated preservation, without a shared database or Flyway clean. */
class LeaderboardMigrationTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-11T04:00:00.123456Z");
    private static final UUID LEGACY_GAME = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
    private static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW.toInstant()); }

    @Test void freshSchemaHasTheLeaderboardIndexAndPreservesExistingQueryIndexesWithoutSeeding() throws Exception {
        String url = "jdbc:h2:mem:leaderboard-fresh-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var flyway = configured(url); flyway.migrate();
            var jdbc = jdbc(connection);
            assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("28");
            assertIndex(connection);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions", Integer.class)).isZero();
            assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        }
    }

    @Test void populatedV27UpgradeAddsOnlyTheIndexAndPreservesRowsIdsAndChecksumsOnRepeat() throws Exception {
        String url = "jdbc:h2:mem:leaderboard-upgrade-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var old = Flyway.configure().configuration(configured(url).getConfiguration()).target("27").load(); old.migrate();
            var jdbc = jdbc(connection); seed(jdbc);
            var before = snapshot(jdbc); var history = history(jdbc); var indexes = indexes(connection);
            var latest = Flyway.configure().configuration(old.getConfiguration()).target("28").load();
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(snapshot(jdbc)).isEqualTo(before);
            assertThat(history(jdbc)).hasSize(history.size() + 1).containsAll(history);
            assertThat(jdbc.queryForObject("SELECT id FROM game_sessions WHERE id=?", UUID.class, LEGACY_GAME).version()).isEqualTo(4);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions WHERE phase='FINISHED'", Integer.class)).isEqualTo(3);
            var board = new LeaderboardRepository(jdbc).findPage(
                    jdbc.queryForObject("SELECT rule_set_id FROM game_sessions WHERE id=?", UUID.class, LEGACY_GAME), true, null, null, 0, 20);
            assertThat(board.getTotalElements()).isEqualTo(1);
            assertThat(board.getContent().getFirst().score()).isEqualTo(100);
            assertThat(board.getContent().getFirst().sessionId().version()).isEqualTo(4);
            assertIndex(connection);
            var afterIndexes = indexes(connection); afterIndexes.remove("IDX_GAME_SESSIONS_LEADERBOARD");
            assertThat(afterIndexes).isEqualTo(indexes);
            var upgradedHistory = history(jdbc);
            assertThat(latest.migrate().migrationsExecuted).isZero(); latest.validate();
            assertThat(snapshot(jdbc)).isEqualTo(before); assertThat(history(jdbc)).isEqualTo(upgradedHistory);
        }
    }

    private Flyway configured(String url) {
        return Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2").target("28").cleanDisabled(true).load();
    }

    private JdbcTemplate jdbc(Connection connection) { return new JdbcTemplate(new SingleConnectionDataSource(connection, true)); }

    private void assertIndex(Connection connection) throws Exception {
        var indexes = indexes(connection);
        assertThat(indexes.get("IDX_GAME_SESSIONS_LEADERBOARD"))
                .containsExactly("RULE_SET_ID:A", "MODE:A", "PHASE:A", "TIMER_ENABLED:A", "FINISHED_AT:A", "PLAYER_ID:A");
        assertThat(indexes).containsKeys("IDX_GAME_SESSIONS_HISTORY", "IDX_GAME_SESSIONS_PLAYER_CREATED", "IDX_GAME_SESSIONS_PRESENTATION_DUE",
                "IDX_GAME_SESSIONS_ANSWER_DUE", "IDX_GAME_SESSIONS_INACTIVITY_DUE");
    }

    private Map<String, List<String>> indexes(Connection connection) throws Exception {
        var columns = new LinkedHashMap<String, TreeMap<Integer, String>>();
        try (var rows = connection.getMetaData().getIndexInfo(null, "PUBLIC", "GAME_SESSIONS", false, false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                if (name != null) columns.computeIfAbsent(name, key -> new TreeMap<>()).put(rows.getInt("ORDINAL_POSITION"),
                        rows.getString("COLUMN_NAME") + ":" + rows.getString("ASC_OR_DESC"));
            }
        }
        var result = new LinkedHashMap<String, List<String>>();
        columns.forEach((name, ordered) -> result.put(name, new ArrayList<>(ordered.values()))); return result;
    }

    private void seed(JdbcTemplate jdbc) {
        UUID player = id(); UUID rule = id(); UUID version = UUID.fromString("19e86e6b-f946-4eb2-94fd-5b32dafdf226");
        jdbc.update("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Preserved history',?,?)", player, NOW, NOW);
        jdbc.update("INSERT INTO auth_sessions(id,player_id,principal_type,created_at,expires_at) VALUES (?,?,'GUEST',?,?)",
                id(), player, NOW, NOW.plusDays(1));
        jdbc.update("""
                INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                    timed_allowed,untimed_allowed,default_timer_enabled,created_at)
                VALUES (?,1,10,120,TRUE,TRUE,TRUE,?)
                """, rule, NOW);
        jdbc.update("INSERT INTO categories(id,code) VALUES (1,'F37_1_MIGRATION')");
        jdbc.update("INSERT INTO subcategories(id,category_id,code) VALUES (1,1,'FIXTURE')");
        jdbc.update("INSERT INTO questions(id,source_id,status,current_version,created_at,updated_at) VALUES (1,'F37_1_LEGACY','ACTIVE',1,?,?)", NOW, NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,1,1,1,1,1,1,'VN','Historical question','A','B','C','D','B','Preserved explanation','history_migration',?,?)
                """, version, "a".repeat(64), NOW);
        UUID account = id();
        jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,role,status,created_at,updated_at,password_changed_at)
                VALUES (?,'leaderboard-migration@example.test','fixture-hash','PLAYER','ACTIVE',?,?,?)
                """, account, NOW, NOW, NOW);
        jdbc.update("UPDATE players SET account_id=? WHERE id=?", account, player);
        var sessions = List.of(LEGACY_GAME, id(), id());
        for (int number = 0; number < sessions.size(); number++) {
            UUID game = sessions.get(number);
            jdbc.update("""
                    INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,active_player_id,created_at)
                    VALUES (?,?,?,'CHALLENGE',?,?,?,?)
                    """, game, player, rule, number != 1, id(), number == 2 ? player : null, NOW);
            jdbc.update("INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,1,1,?)",
                    id(), game, version);
            if (number < 2) {
                jdbc.update("UPDATE game_sessions SET phase='FINISHED',result='ABANDONED',finished_at=? WHERE id=?", NOW.plusSeconds(5), game);
                jdbc.update("""
                        INSERT INTO game_presentation_commands(id,session_id,request_id,action,phase,recorded_at,
                            exit_from_phase,timer_enabled,score,guaranteed_score,result,finished_at)
                        VALUES (?,?,?,'ABANDON','FINISHED',?,'CREATED',?,0,0,'ABANDONED',?)
                        """, id(), game, id(), NOW.plusSeconds(5), number != 1, NOW.plusSeconds(5));
            }
        }
        UUID won = UUID.fromString("a54d1cc2-2209-4f43-9d51-bc6b2baab388");
        jdbc.update("""
                INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,created_at)
                VALUES (?,?,?,'CHALLENGE',TRUE,?,?)
                """, won, player, rule, id(), NOW);
        jdbc.update("INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,1,1,?)", id(), won, version);
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',current_question_number=1,presented_at=?,
                    presentation_expires_at=?,answer_started_at=?,expires_at=?,score=100,guaranteed_score=100,
                    last_answered_at=?,result='WON',finished_at=? WHERE id=?
                """, NOW, NOW.plusSeconds(10), NOW.plusSeconds(1), NOW.plusSeconds(31), NOW.plusSeconds(2), NOW.plusSeconds(2), won);
        jdbc.update("""
                INSERT INTO game_answers(id,session_id,question_number,selected_option,correct_option,outcome,timer_enabled,
                    answer_started_at,expires_at,answered_at,recorded_at,score,guaranteed_score,phase,won)
                VALUES (?,?,1,'B','B','CORRECT',TRUE,?,?,?,?,100,100,'FINISHED',TRUE)
                """, id(), won, NOW.plusSeconds(1), NOW.plusSeconds(31), NOW.plusSeconds(2), NOW.plusSeconds(2));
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

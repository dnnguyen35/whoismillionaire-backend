package com.whoisthegambleking.backend.migration;

import com.whoisthegambleking.backend.service.FixedChallengeRuleService;
import com.whoisthegambleking.backend.support.QuestionReportFixtures;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FixedChallengeRuleMigrationTest {
    @Test
    void v30PreservesLegacyRulesSessionsReceiptsAndHistoryAndEnforcesUniqueSystemKey() throws Exception {
        String url = "jdbc:h2:mem:fixed-rule-upgrade-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var old = configured(url, "29");
            old.migrate();
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            var legacy = QuestionReportFixtures.seed(jdbc);
            var secondRule = QuestionReportFixtures.id();
            jdbc.update("""
                    INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                        timed_allowed,untimed_allowed,default_timer_enabled,created_at)
                    SELECT ?,question_count,presentation_seconds,inactivity_seconds,
                        timed_allowed,untimed_allowed,default_timer_enabled,created_at
                    FROM game_rule_sets WHERE id=?
                    """, secondRule, legacy.rule());
            var before = snapshot(jdbc);
            var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");

            var latest = configured(url, "30");
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
            var after = snapshot(jdbc);
            after.get("GAME_RULE_SETS").forEach(row -> assertThat(row.remove("SYSTEM_KEY")).isNull());
            assertThat(after).isEqualTo(before);
            assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                    .hasSize(history.size() + 1).containsAll(history);
            var migrated = snapshot(jdbc);
            assertThat(latest.migrate().migrationsExecuted).isZero();
            latest.validate();
            assertThat(snapshot(jdbc)).isEqualTo(migrated);

            jdbc.update("UPDATE game_rule_sets SET system_key=? WHERE id=?", FixedChallengeRuleService.SYSTEM_KEY, legacy.rule());
            assertThatThrownBy(() -> jdbc.update("UPDATE game_rule_sets SET system_key=? WHERE id=?",
                    FixedChallengeRuleService.SYSTEM_KEY, secondRule)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT system_key FROM game_rule_sets WHERE id=?", String.class, secondRule)).isNull();
        }
    }

    private Flyway configured(String url, String target) {
        return Flyway.configure().dataSource(url, "sa", "").locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .target(target).cleanDisabled(true).load();
    }

    private Map<String, List<Map<String, Object>>> snapshot(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME <> 'flyway_schema_history' ORDER BY TABLE_NAME", String.class)) {
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + (table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : "id")));
        }
        return result;
    }
}

package com.whoisthegambleking.backend.migration;

import com.whoisthegambleking.backend.support.QuestionReportFixtures;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Standalone disposable H2: DDL and populated history preservation, never Flyway clean. */
class QuestionReportMigrationTest {
    @Test void freshSchemaHasReportConstraintsIndexesAndNoSeed() throws Exception {
        String url = "jdbc:h2:mem:report-fresh-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var flyway = configured(url, "29"); flyway.migrate();
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("29");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_reports", Integer.class)).isZero();
            assertThat(jdbc.queryForList("SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES WHERE TABLE_NAME='QUESTION_REPORTS'", String.class))
                    .contains("IDX_QUESTION_REPORTS_OWNER_CREATED", "IDX_QUESTION_REPORTS_STATUS_CREATED", "IDX_QUESTION_REPORTS_CREATED", "IDX_QUESTION_REPORTS_VERSION_CREATED");
            assertThat(jdbc.queryForList("SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE TABLE_NAME='QUESTION_REPORTS'", String.class))
                    .contains("FK_QUESTION_REPORT_OWNER", "FK_QUESTION_REPORT_VERSION", "FK_QUESTION_REPORT_ENCOUNTER",
                            "FK_QUESTION_REPORT_REVIEWER", "UQ_QUESTION_REPORT_REQUEST", "UQ_QUESTION_REPORT_VERSION", "CK_QUESTION_REPORT_STATE");
            assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
        }
    }

    @Test void populatedV28UpgradePreservesAllOldRowsChecksumsAndUuidReferencesOnRepeat() throws Exception {
        String url = "jdbc:h2:mem:report-upgrade-" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var old = configured(url, "28"); old.migrate();
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            var fixture = QuestionReportFixtures.seed(jdbc);
            var before = snapshot(jdbc);
            var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
            var latest = configured(url, "29");
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(snapshot(jdbc)).isEqualTo(before);
            assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""))
                    .hasSize(history.size() + 1).containsAll(history);
            assertThat(jdbc.queryForObject("SELECT player_id FROM game_sessions WHERE id=?", UUID.class, fixture.game()).version()).isEqualTo(4);
            assertThat(jdbc.queryForObject("SELECT question_version_id FROM game_session_questions WHERE session_id=?", UUID.class, fixture.game()))
                    .isEqualTo(fixture.version());
            assertThat(latest.migrate().migrationsExecuted).isZero(); latest.validate();
            assertThat(snapshot(jdbc)).isEqualTo(before);
        }
    }

    private Flyway configured(String url, String target) {
        return Flyway.configure().dataSource(url, "sa", "").locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .target(target).cleanDisabled(true).load();
    }

    private Map<String, List<Map<String, Object>>> snapshot(JdbcTemplate jdbc) {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME NOT IN ('flyway_schema_history','QUESTION_REPORTS') ORDER BY TABLE_NAME", String.class)) {
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + (table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : "id")));
        }
        return result;
    }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class QuestionStatusIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:question-status-" + UUID.randomUUID();
    private final QuestionService service;
    private final QuestionImportService importer;
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    QuestionStatusIntegrationTest(QuestionService service, QuestionImportService importer, JdbcTemplate jdbc) {
        this.service = service;
        this.importer = importer;
        this.jdbc = jdbc;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration {
        @Bean
        @Primary
        Clock statusTestClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
    }

    @BeforeEach
    void seedOnlyThisTestDatabase() {
        String actualUrl = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
        assertThat(actualUrl).isEqualTo(DATABASE_URL);
        assertThat(AopUtils.isAopProxy(service)).isTrue();
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        jdbc.update("DELETE FROM question_versions");
        jdbc.update("DELETE FROM questions");
        jdbc.update("DELETE FROM subcategories");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM admin_audit_logs");
        var created = importer.importJson(json.writeValueAsBytes(List.of(
                row("Q_TARGET", "Original question?"), row("Q_OTHER", "Unrelated question?"))), false, "fixture-admin");
        assertThat(created.created()).isEqualTo(2);
        assertThat(created.errors()).isEmpty();
        var updated = importer.importJson(json.writeValueAsBytes(List.of(row("Q_TARGET", "Current question?"))), false, "fixture-admin");
        assertThat(updated.updated()).isEqualTo(1);
        assertThat(updated.errors()).isEmpty();
        jdbc.update("UPDATE questions SET status = 'ACTIVE' WHERE source_id = 'Q_OTHER'");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("transitions")
    void changesOnlyTargetStatusRevisionTimestampAndAppendsOneAudit(QuestionStatus from, QuestionStatus to) {
        seedStatus(from);
        var before = snapshot();
        var original = service.get("Q_TARGET", null);

        var response = service.changeStatus("Q_TARGET", to, "status-admin");

        var after = snapshot();
        assertThat(response.status()).isEqualTo(to);
        assertThat(response).usingRecursiveComparison().ignoringFields("status").isEqualTo(original);
        assertThat(service.get("Q_TARGET", null)).isEqualTo(response);
        var expectedQuestions = before.get("questions").stream().map(stored -> {
            var expected = new LinkedHashMap<>(stored);
            if ("Q_TARGET".equals(stored.get("SOURCE_ID"))) {
                expected.put("STATUS", to.name());
                expected.put("REVISION", 10L);
                expected.put("UPDATED_AT", NOW.atOffset(ZoneOffset.UTC));
            }
            return expected;
        }).toList();
        assertThat(after.get("questions")).containsExactlyElementsOf(expectedQuestions);
        for (String table : List.of("categories", "subcategories", "question_versions")) {
            assertThat(after.get(table)).as("unchanged %s", table).isEqualTo(before.get(table));
        }
        assertThat(after.get("question_versions")).hasSize(3);
        assertThat(service.get("Q_TARGET", 1).question()).isEqualTo("Original question?");
        assertThat(response.version()).isEqualTo(2);
        assertThat(after.get("admin_audit_logs")).hasSize(before.get("admin_audit_logs").size() + 1)
                .containsAll(before.get("admin_audit_logs"));
        var addedAudit = after.get("admin_audit_logs").stream()
                .filter(audit -> !before.get("admin_audit_logs").contains(audit)).toList();
        assertThat(addedAudit).singleElement().satisfies(audit -> {
            assertThat(audit.get("ID")).isInstanceOf(UUID.class);
            assertThat(audit.get("ACTOR_ID")).isEqualTo("status-admin");
            assertThat(audit.get("ACTION")).isEqualTo("QUESTION_STATUS_CHANGED");
            assertThat(audit.get("TARGET_ID")).isEqualTo("Q_TARGET");
            assertThat(audit.get("SUMMARY")).isEqualTo(from + " -> " + to);
            assertThat(((OffsetDateTime) audit.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
        });
        // Repeating a successful status request must not add a second audit/update.
        assertThat(service.changeStatus("Q_TARGET", to, "another-admin")).isEqualTo(response);
        assertThat(snapshot()).isEqualTo(after);
    }

    static Stream<Arguments> transitions() {
        return Arrays.stream(QuestionStatus.values()).flatMap(from -> Arrays.stream(QuestionStatus.values())
                .filter(to -> to != from).map(to -> Arguments.of(from, to)));
    }

    @ParameterizedTest
    @EnumSource(QuestionStatus.class)
    void sameStatusPreservesEveryStoredFieldAndCreatesNoAudit(QuestionStatus status) {
        seedStatus(status);
        var before = snapshot();
        var original = service.get("Q_TARGET", null);

        assertThat(service.changeStatus("Q_TARGET", status, "status-admin")).isEqualTo(original);
        assertThat(service.changeStatus("Q_TARGET", status, "another-admin")).isEqualTo(original);

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void missingQuestionReturnsNotFoundAndLeavesAllRowsUntouched() {
        var before = snapshot();

        assertThatThrownBy(() -> service.changeStatus("Q_MISSING", QuestionStatus.ACTIVE, "status-admin"))
                .isInstanceOf(AppException.class)
                .satisfies(error -> {
                    var exception = (AppException) error;
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.QUESTION_NOT_FOUND);
                    assertThat(exception.getStatus().value()).isEqualTo(404);
                });

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void auditFailureRollsBackTheStatusChange() {
        seedStatus(QuestionStatus.ACTIVE);
        var before = snapshot();
        // Fault injection belongs only to this disposable H2 database, not Flyway.
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT test_reject_status_actor CHECK (actor_id <> 'rollback-admin')");
        try {
            assertThatThrownBy(() -> service.changeStatus("Q_TARGET", QuestionStatus.DISABLED, "rollback-admin"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("TEST_REJECT_STATUS_ACTOR");

            assertThat(snapshot()).isEqualTo(before);
            assertThat(service.get("Q_TARGET", null).status()).isEqualTo(QuestionStatus.ACTIVE);
        } finally {
            jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT test_reject_status_actor");
        }
    }

    private void seedStatus(QuestionStatus status) {
        jdbc.update("UPDATE questions SET status = ?, revision = 9, created_at = ?, updated_at = ? WHERE source_id = 'Q_TARGET'",
                status.name(), NOW.minusSeconds(3600).atOffset(ZoneOffset.UTC), NOW.minusSeconds(600).atOffset(ZoneOffset.UTC));
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        // No @Transactional test: these reads happen after service commit/rollback.
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions", "admin_audit_logs")) {
            rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return rows;
    }
}

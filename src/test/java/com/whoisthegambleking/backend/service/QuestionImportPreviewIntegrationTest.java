package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.response.ImportReport;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.CategoryRepository;
import com.whoisthegambleking.backend.repository.QuestionRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.SubcategoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class QuestionImportPreviewIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:import-preview-" + UUID.randomUUID();
    private static final List<String> TABLES = List.of(
            "categories", "subcategories", "questions", "question_versions", "admin_audit_logs");

    private final QuestionImportService importer;
    private final CategoryRepository categories;
    private final SubcategoryRepository subcategories;
    private final QuestionRepository questions;
    private final QuestionVersionRepository versions;
    private final AdminAuditLogRepository audits;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().build();
    private final QuestionImportValidator validator = new QuestionImportValidator();

    @Autowired
    QuestionImportPreviewIntegrationTest(QuestionImportService importer, CategoryRepository categories,
            SubcategoryRepository subcategories, QuestionRepository questions,
            QuestionVersionRepository versions, AdminAuditLogRepository audits,
            JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.importer = importer;
        this.categories = categories;
        this.subcategories = subcategories;
        this.questions = questions;
        this.versions = versions;
        this.audits = audits;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        // Override external datasource settings: this test can never use dev/prod data.
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
    }

    @BeforeEach
    void resetOnlyThisTestDatabase() {
        String actualUrl = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
        assertThat(actualUrl).isEqualTo(DATABASE_URL);
        assertThat(AopUtils.isAopProxy(importer)).isTrue();
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        jdbc.update("DELETE FROM question_versions");
        jdbc.update("DELETE FROM questions");
        jdbc.update("DELETE FROM subcategories");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM admin_audit_logs");
    }

    @Test
    void previewsSyntheticQuestionsWithoutInsertingAnyRows() throws IOException {
        byte[] bank;
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream(
                "/fixtures/question-import-sample.json"))) {
            bank = input.readAllBytes();
        }
        var before = snapshot();

        var report = importer.importJson(bank, true, "preview-admin");

        assertReport(report, 3, 3, 0, 0);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(snapshot().values()).allSatisfy(rows -> assertThat(rows).isEmpty());
    }

    @Test
    void countsCreateUpdateSkipAndPreservesCommittedContentVersionsStatusesAndAudit() {
        var unchanged = row("Q_UNCHANGED", "Existing unchanged question?");
        var changed = row("Q_CHANGED", "Existing changed question?");
        seed(unchanged, QuestionStatus.ACTIVE, true);
        seed(changed, QuestionStatus.DISABLED, false);
        var before = snapshot();
        assertThat(before.get("question_versions")).hasSize(3);
        assertThat(before.get("admin_audit_logs")).hasSize(2);

        var newQuestion = withCatalog(row("Q_NEW", "A new question?"), "NEW_CATEGORY", "NEW_SUBCATEGORY");
        var newContent = withCatalog(row("Q_CHANGED", "Replacement content?"), "CHANGED_CATEGORY", "CHANGED_SUBCATEGORY");
        var report = preview(List.of(newQuestion, newContent, unchanged));

        assertReport(report, 3, 1, 1, 1);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM questions WHERE source_id = 'Q_UNCHANGED'", String.class)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT current_version FROM questions WHERE source_id = 'Q_UNCHANGED'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM questions WHERE source_id = 'Q_CHANGED'", String.class)).isEqualTo("DISABLED");
    }

    @Test
    void normalizedEquivalentContentIsSkippedWithoutChangingActiveQuestion() {
        var original = row("Q_NORMALIZED", row().question());
        seed(original, QuestionStatus.ACTIVE, false);
        var before = snapshot();

        var report = preview(List.of(row("  Q_NORMALIZED ", "  " + row().question() + "\n")));

        assertReport(report, 1, 0, 0, 1);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void repeatedPreviewReturnsSameReportWithoutWritingBetweenCalls() {
        seed(row("Q_REPEAT", "Original content?"), QuestionStatus.ACTIVE, false);
        var before = snapshot();
        var input = List.of(row("Q_REPEAT", "Changed content?"), row("Q_REPEAT_NEW", "New content?"));

        var first = preview(input);
        assertThat(snapshot()).isEqualTo(before);
        var second = preview(input);

        assertReport(first, 2, 1, 1, 0);
        assertThat(second).isEqualTo(first);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void validationErrorsPreserveExistingDataAndDoNotPartiallyPreviewValidRows() {
        seed(row("Q_EXISTING", "Existing content?"), QuestionStatus.ACTIVE, false);
        var before = snapshot();

        var report = preview(List.of(row("Q_VALID", "Valid new question?"), row("Q_INVALID", " ")));

        assertThat(report.preview()).isTrue();
        assertThat(report.applied()).isFalse();
        assertThat(report.total()).isEqualTo(2);
        assertThat(report.created()).isZero();
        assertThat(report.updated()).isZero();
        assertThat(report.skipped()).isZero();
        assertThat(report.errors()).anySatisfy(error -> {
            assertThat(error.index()).isEqualTo(1);
            assertThat(error.sourceId()).isEqualTo("Q_INVALID");
            assertThat(error.field()).isEqualTo("question");
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void malformedJsonLeavesCommittedDataUntouched() {
        seed(row("Q_EXISTING", "Existing content?"), QuestionStatus.ACTIVE, false);
        var before = snapshot();

        assertThatThrownBy(() -> importer.importJson("{invalid".getBytes(StandardCharsets.UTF_8), true, "preview-admin"))
                .isInstanceOf(AppException.class)
                .satisfies(error -> assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.INVALID_JSON));

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void emptyArrayReportsValidationErrorWithoutCreatingCatalogData() {
        var before = snapshot();
        var report = preview(List.of());
        assertThat(report.preview()).isTrue();
        assertThat(report.applied()).isFalse();
        assertThat(report.total()).isZero();
        assertThat(report.errors()).singleElement().satisfies(error -> assertThat(error.field()).isEqualTo("file"));
        assertThat(snapshot()).isEqualTo(before);
    }

    private ImportReport preview(List<QuestionImportRequest> input) {
        // Do not wrap the test in @Transactional: service transactions must finish
        // before JDBC assertions, so test rollback cannot hide accidental writes.
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        return importer.importJson(json.writeValueAsBytes(input), true, "preview-admin");
    }

    private void assertReport(ImportReport report, int total, int created, int updated, int skipped) {
        assertThat(report.preview()).isTrue();
        assertThat(report.applied()).isFalse();
        assertThat(report.errors()).isEmpty();
        assertThat(report.total()).isEqualTo(total);
        assertThat(report.created()).isEqualTo(created);
        assertThat(report.updated()).isEqualTo(updated);
        assertThat(report.skipped()).isEqualTo(skipped);
    }

    private void seed(QuestionImportRequest input, QuestionStatus status, boolean withHistory) {
        // Commit fixtures using real repositories, not the JSON import commit path.
        var data = validator.normalized(input);
        transactions.executeWithoutResult(transaction -> {
            var category = categories.findByCode(data.category()).orElseGet(() -> categories.save(new Category(data.category())));
            var subcategory = subcategories.findByCategoryIdAndCode(category.getId(), data.subcategory())
                    .orElseGet(() -> subcategories.save(new Subcategory(category, data.subcategory())));
            var question = questions.save(new Question(data.id(), NOW.minusSeconds(3600)));
            if (withHistory) {
                var old = validator.normalized(row(data.id(), "Earlier historical question?"));
                versions.save(new QuestionVersion(question, category, subcategory, old, hash(old), NOW.minusSeconds(3600)));
                question.nextVersion(NOW);
            }
            question.changeStatus(status, NOW);
            versions.save(new QuestionVersion(question, category, subcategory, data, hash(data), NOW));
            audits.save(new AdminAuditLog("fixture-admin", "FIXTURE", data.id(), "Committed preview fixture", NOW));
        });
    }

    private String hash(QuestionImportRequest input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input)));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private QuestionImportRequest withCatalog(QuestionImportRequest input, String category, String subcategory) {
        return new QuestionImportRequest(input.id(), input.tier(), input.difficulty(), category,
                subcategory, input.region(), input.question(), input.options(), input.correctAnswer(),
                input.explanation(), input.conceptKey());
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var data = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) data.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        return data;
    }
}

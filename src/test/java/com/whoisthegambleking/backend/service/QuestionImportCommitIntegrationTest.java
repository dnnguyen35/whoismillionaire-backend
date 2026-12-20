package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.response.ImportReport;
import com.whoisthegambleking.backend.dto.response.QuestionResponse;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class QuestionImportCommitIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:import-commit-" + UUID.randomUUID();
    private final QuestionImportService importer;
    private final QuestionService questionService;
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();
    private final QuestionImportValidator validator = new QuestionImportValidator();

    @Autowired
    QuestionImportCommitIntegrationTest(QuestionImportService importer, QuestionService questionService, JdbcTemplate jdbc) {
        this.importer = importer;
        this.questionService = questionService;
        this.jdbc = jdbc;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration {
        @Bean
        @Primary
        Clock importTestClock() {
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
    void commitsSyntheticQuestionsWithCompleteContentCatalogRelationshipsAndAudit() throws IOException {
        byte[] bank;
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream(
                "/fixtures/question-import-sample.json"))) {
            bank = input.readAllBytes();
        }
        List<QuestionImportRequest> source = json.readerForListOf(QuestionImportRequest.class).readValue(bank);
        var expected = source.stream().map(validator::normalized).toList();
        assertThat(expected).hasSize(3);

        var report = importer.importJson(bank, false, "commit-admin");

        // No @Transactional test: the service has committed before JDBC reads on
        // separate connections. A test rollback cannot conceal missing persistence.
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertCreated(report, 3);
        assertThat(count("questions")).isEqualTo(3);
        assertThat(count("question_versions")).isEqualTo(3);
        assertThat(count("categories")).isEqualTo(expected.stream().map(QuestionImportRequest::category).distinct().count());
        assertThat(count("subcategories")).isEqualTo(expected.stream()
                .map(data -> List.of(data.category(), data.subcategory())).distinct().count());
        assertThat(jdbc.queryForList("SELECT source_id FROM questions", String.class))
                .containsExactlyInAnyOrderElementsOf(source.stream().map(QuestionImportRequest::id).toList());
        assertThat(jdbc.queryForList("SELECT id FROM questions ORDER BY id", Long.class))
                .hasSize(3).doesNotHaveDuplicates().allSatisfy(id -> assertThat(id).isPositive()).isSorted();

        var persisted = jdbc.queryForList("""
                SELECT q.source_id, q.status, q.current_version, q.created_at AS question_created_at,
                       q.updated_at, v.*, c.code AS category_code, s.code AS subcategory_code,
                       s.category_id AS subcategory_category_id
                FROM questions q JOIN question_versions v ON v.question_id = q.id
                JOIN categories c ON c.id = v.category_id
                JOIN subcategories s ON s.id = v.subcategory_id
                ORDER BY q.source_id
                """);
        assertThat(persisted).hasSize(3);
        var byId = expected.stream().collect(java.util.stream.Collectors.toMap(QuestionImportRequest::id, data -> data));
        for (var stored : persisted) {
            var data = byId.get((String) stored.get("SOURCE_ID"));
            assertThat(data).isNotNull();
            assertThat(stored.get("STATUS")).isEqualTo("ACTIVE");
            assertThat(stored.get("CURRENT_VERSION")).isEqualTo(1);
            assertThat(stored.get("VERSION")).isEqualTo(1);
            assertThat(stored.get("ID")).isInstanceOf(UUID.class);
            assertThat(stored.get("TIER")).isEqualTo(data.tier());
            assertThat(stored.get("DIFFICULTY")).isEqualTo(data.difficulty());
            assertThat(stored.get("CATEGORY_CODE")).isEqualTo(data.category());
            assertThat(stored.get("SUBCATEGORY_CODE")).isEqualTo(data.subcategory());
            assertThat(stored.get("SUBCATEGORY_CATEGORY_ID")).isEqualTo(stored.get("CATEGORY_ID"));
            assertThat(stored.get("REGION")).isEqualTo(data.region());
            assertThat(stored.get("QUESTION_TEXT")).isEqualTo(data.question());
            for (String label : List.of("A", "B", "C", "D")) {
                assertThat(stored.get("OPTION_" + label)).isEqualTo(data.options().get(label));
            }
            assertThat(stored.get("CORRECT_ANSWER")).isEqualTo(data.correctAnswer());
            assertThat(stored.get("EXPLANATION")).isEqualTo(data.explanation());
            assertThat(stored.get("CONCEPT_KEY")).isEqualTo(data.conceptKey());
            assertThat(stored.get("CONTENT_HASH")).isEqualTo(hash(data));
            for (String column : List.of("QUESTION_CREATED_AT", "UPDATED_AT", "CREATED_AT")) {
                assertThat(((OffsetDateTime) stored.get(column)).toInstant()).isEqualTo(NOW);
            }
        }
        assertAudit(1, "created=3,updated=0,skipped=0");
    }

    @Test
    void reusesCatalogsAcrossCommittedBatchesAndScopesSubcategoriesToTheirCategory() {
        var first = withCatalog(row("Q_FIRST", "First question?"), "CAT_ONE", "SHARED_SUB");
        assertCreated(commit(List.of(first)), 1);
        Long originalCategoryId = jdbc.queryForObject("SELECT id FROM categories WHERE code = 'CAT_ONE'", Long.class);
        Long originalSubcategoryId = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id = ?", Long.class, originalCategoryId);
        Long originalQuestionId = jdbc.queryForObject("SELECT id FROM questions WHERE source_id = 'Q_FIRST'", Long.class);

        var sameCatalog = withCatalog(row("Q_SECOND", "Second question?"), "CAT_ONE", "SHARED_SUB");
        var newSubcategory = withCatalog(row("Q_THIRD", "Third question?"), "CAT_ONE", "OTHER_SUB");
        var otherCategory = withCatalog(row("Q_FOURTH", "Fourth question?"), "CAT_TWO", "SHARED_SUB");
        assertCreated(commit(List.of(sameCatalog, newSubcategory, otherCategory)), 3);

        assertThat(count("questions")).isEqualTo(4);
        assertThat(count("question_versions")).isEqualTo(4);
        assertThat(count("categories")).isEqualTo(2);
        assertThat(count("subcategories")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT id FROM categories WHERE code = 'CAT_ONE'", Long.class)).isEqualTo(originalCategoryId);
        assertThat(jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id = ? AND code = 'SHARED_SUB'", Long.class, originalCategoryId))
                .isEqualTo(originalSubcategoryId);
        assertThat(jdbc.queryForObject("""
                SELECT v.subcategory_id FROM question_versions v JOIN questions q ON q.id = v.question_id
                WHERE q.source_id = 'Q_SECOND'
                """, Long.class)).isEqualTo(originalSubcategoryId);
        assertThat(jdbc.queryForList("SELECT id FROM questions WHERE source_id <> 'Q_FIRST'", Long.class))
                .allSatisfy(id -> assertThat(id).isGreaterThan(originalQuestionId));
        assertAudit(2, "created=1,updated=0,skipped=0", "created=3,updated=0,skipped=0");
    }

    @Test
    void repeatedSyntheticImportsSkipAllQuestionsWithoutChangingStoredRows() throws IOException {
        byte[] bank;
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream(
                "/fixtures/question-import-sample.json"))) {
            bank = input.readAllBytes();
        }
        assertCreated(importer.importJson(bank, false, "commit-admin"), 3);
        var before = snapshot();

        for (int retry = 1; retry <= 2; retry++) {
            var report = importer.importJson(bank, false, "commit-admin");

            assertSkipped(report, 3);
            assertCatalogUnchanged(before);
            assertThat(count("admin_audit_logs")).isEqualTo(1 + retry);
        }
        assertAudit(3, "created=3,updated=0,skipped=0",
                "created=0,updated=0,skipped=3", "created=0,updated=0,skipped=3");
    }

    @ParameterizedTest
    @EnumSource(QuestionStatus.class)
    void equivalentNormalizedContentActivatesWithoutChangingVersionOrHash(QuestionStatus status) {
        var original = row("Q_EQUIVALENT", "Câu hỏi có dấu tiếng Việt?");
        assertCreated(commit(List.of(original)), 1);
        jdbc.update("UPDATE questions SET status = ?, revision = 7, updated_at = ? WHERE source_id = ?",
                status.name(), NOW.minusSeconds(600).atOffset(ZoneOffset.UTC), original.id());
        var before = snapshot();
        var reorderedOptions = new LinkedHashMap<String, String>();
        for (String label : List.of("D", "C", "B", "A")) {
            reorderedOptions.put(label, equivalentText(original.options().get(label)));
        }
        var equivalent = new QuestionImportRequest(equivalentText(original.id()), original.tier(),
                original.difficulty(), equivalentText(original.category()), equivalentText(original.subcategory()),
                equivalentText(original.region()), equivalentText(original.question()), reorderedOptions,
                original.correctAnswer(), equivalentText(original.explanation()), equivalentText(original.conceptKey()));
        assertThat(json.writeValueAsBytes(equivalent)).isNotEqualTo(json.writeValueAsBytes(original));

        boolean alreadyActive = status == QuestionStatus.ACTIVE;
        int updated = alreadyActive ? 0 : 1;
        int skipped = alreadyActive ? 1 : 0;
        var preview = importer.importJson(json.writeValueAsBytes(List.of(equivalent)), true, "commit-admin");
        assertThat(preview.applied()).isFalse();
        assertThat(preview.updated()).isEqualTo(updated);
        assertThat(preview.skipped()).isEqualTo(skipped);
        assertThat(snapshot()).isEqualTo(before);

        assertCounts(commit(List.of(equivalent)), 1, 0, updated, skipped);
        var after = snapshot();
        var expectedQuestion = new LinkedHashMap<>(before.get("questions").getFirst());
        if (!alreadyActive) {
            expectedQuestion.put("STATUS", "ACTIVE");
            expectedQuestion.put("REVISION", 8L);
            expectedQuestion.put("UPDATED_AT", NOW.atOffset(ZoneOffset.UTC));
        }
        assertThat(after.get("questions")).containsExactly(expectedQuestion);
        for (String table : List.of("categories", "subcategories", "question_versions")) {
            assertThat(after.get(table)).as(table).isEqualTo(before.get(table));
        }
        assertSkipped(commit(List.of(original)), 1);
        assertCatalogUnchanged(after);

        assertAudit(3, "created=1,updated=0,skipped=0",
                "created=0,updated=" + updated + ",skipped=" + skipped, "created=0,updated=0,skipped=1");
    }

    @ParameterizedTest
    @EnumSource(QuestionStatus.class)
    void changedContentCreatesVersionTwoAndPreservesOriginalAcrossStatuses(QuestionStatus status) {
        var original = row("Q_HISTORY", "Original question?");
        assertCreated(commit(List.of(original)), 1);
        jdbc.update("UPDATE questions SET status = ?, revision = 7, created_at = ?, updated_at = ? WHERE source_id = ?",
                status.name(), NOW.minusSeconds(3600).atOffset(ZoneOffset.UTC),
                NOW.minusSeconds(600).atOffset(ZoneOffset.UTC), original.id());
        var before = snapshot();
        var originalDto = questionService.get(original.id(), 1);
        var changed = new QuestionImportRequest(original.id(), 3, 9, "NEW_CATEGORY", "NEW_SUBCATEGORY", "GLOBAL",
                "Revised question?", Map.of("A", "One", "B", "Two", "C", "Three", "D", "Four"),
                "D", "Revised explanation", "revised.question.concept");

        assertCounts(commit(List.of(changed)), 1, 0, 1, 0);

        var after = snapshot();
        var expectedQuestion = new LinkedHashMap<>(before.get("questions").getFirst());
        expectedQuestion.put("STATUS", "ACTIVE");
        expectedQuestion.put("CURRENT_VERSION", 2);
        expectedQuestion.put("REVISION", 8L);
        expectedQuestion.put("UPDATED_AT", NOW.atOffset(ZoneOffset.UTC));
        assertThat(after.get("questions")).containsExactly(expectedQuestion);
        assertThat(after.get("question_versions")).hasSize(2).containsAll(before.get("question_versions"));
        assertThat(after.get("categories")).hasSize(2).containsAll(before.get("categories"));
        assertThat(after.get("subcategories")).hasSize(2).containsAll(before.get("subcategories"));
        assertThat(after.get("admin_audit_logs")).containsAll(before.get("admin_audit_logs"));

        var current = questionService.get(original.id(), null);
        var historical = questionService.get(original.id(), 1);
        assertContent(current, changed, 2);
        assertThat(current.internalId()).isEqualTo(originalDto.internalId());
        assertThat(current.versionId()).isNotEqualTo(originalDto.versionId());
        assertThat(current.status()).isEqualTo(QuestionStatus.ACTIVE);
        assertThat(current.createdAt()).isEqualTo(NOW);
        assertThat(questionService.get(original.id(), 2)).isEqualTo(current);
        assertContent(historical, original, 1);
        // Status belongs to the question aggregate, while historical content stays immutable.
        assertThat(historical).usingRecursiveComparison().ignoringFields("status").isEqualTo(originalDto);
        assertThat(historical.status()).isEqualTo(QuestionStatus.ACTIVE);
        assertThat(jdbc.queryForObject("SELECT content_hash FROM question_versions WHERE id = ?", String.class,
                current.versionId())).isEqualTo(hash(validator.normalized(changed)))
                .isNotEqualTo(before.get("question_versions").getFirst().get("CONTENT_HASH"));
        assertAudit(2, "created=1,updated=0,skipped=0", "created=0,updated=1,skipped=0");
    }

    @Test
    void mixedImportAndAdminRevertKeepAllThreeVersionsAndUnchangedQuestions() {
        var original = row("Q_TARGET", "Original target question?");
        var unchanged = row("Q_UNCHANGED", "Unchanged question?");
        assertCreated(commit(List.of(original, unchanged)), 2);
        var originalDto = questionService.get(original.id(), 1);
        var unchangedDto = questionService.get(unchanged.id(), null);
        var before = snapshot();
        var changed = row(original.id(), "Changed target question?");
        var added = row("Q_NEW", "New question?");

        assertCounts(commit(List.of(added, changed, unchanged)), 3, 1, 1, 1);

        var afterMixed = snapshot();
        assertThat(afterMixed.get("question_versions")).hasSize(4).containsAll(before.get("question_versions"));
        assertThat(afterMixed.get("questions")).contains(before.get("questions").stream()
                .filter(question -> unchanged.id().equals(question.get("SOURCE_ID"))).findFirst().orElseThrow());
        assertThat(questionService.get(unchanged.id(), null)).isEqualTo(unchangedDto);
        var secondDto = questionService.get(original.id(), 2);
        assertContent(secondDto, changed, 2);

        // Returning to earlier content still appends a new version: only the current
        // content is compared for skipping, and no historical row is reused or edited.
        assertCounts(importer.update(original.id(), original, "commit-admin"), 1, 0, 1, 0);

        var afterRevert = snapshot();
        assertThat(afterRevert.get("question_versions")).hasSize(5).containsAll(afterMixed.get("question_versions"));
        assertThat(afterRevert.get("questions")).hasSize(3);
        assertThat(afterRevert.get("categories")).isEqualTo(before.get("categories"));
        assertThat(afterRevert.get("subcategories")).isEqualTo(before.get("subcategories"));
        assertThat(questionService.get(original.id(), 1)).usingRecursiveComparison().ignoringFields("status").isEqualTo(originalDto);
        assertThat(questionService.get(original.id(), 2)).usingRecursiveComparison().ignoringFields("status").isEqualTo(secondDto);
        var reverted = questionService.get(original.id(), null);
        assertContent(reverted, original, 3);
        assertThat(reverted.internalId()).isEqualTo(originalDto.internalId());
        assertThat(reverted.versionId()).isNotIn(originalDto.versionId(), secondDto.versionId());
        assertThat(reverted.status()).isEqualTo(QuestionStatus.DRAFT);
        assertThat(questionService.get(unchanged.id(), null)).isEqualTo(unchangedDto);
        assertThat(jdbc.queryForObject("SELECT content_hash FROM question_versions WHERE id = ?", String.class,
                reverted.versionId())).isEqualTo(hash(validator.normalized(original)));

        assertSkipped(importer.update(original.id(), original, "commit-admin"), 1);
        assertCatalogUnchanged(afterRevert);
        assertAudit(4, "created=2,updated=0,skipped=0", "created=1,updated=1,skipped=1",
                "created=0,updated=1,skipped=0", "created=0,updated=0,skipped=1");
    }

    @Test
    void newV7RowsCoexistWithLegacyV4IdsWithoutRewritingHistory() {
        var original = row("Q_LEGACY", "Original legacy question?");
        assertCreated(commit(List.of(original)), 1);
        UUID legacyVersionId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID legacyAuditId = UUID.fromString("00000000-0000-4000-8000-000000000002");
        // Seed pre-change identifiers only in this guarded disposable test database.
        jdbc.update("UPDATE question_versions SET id = ?", legacyVersionId);
        jdbc.update("UPDATE admin_audit_logs SET id = ?", legacyAuditId);
        var legacy = snapshot();
        assertThat(legacyVersionId.version()).isEqualTo(4);
        var questionId = questionService.get(original.id(), null).internalId();

        assertSkipped(commit(List.of(original)), 1);
        assertCatalogUnchanged(legacy);
        assertCounts(commit(List.of(row(original.id(), "Changed legacy question?"),
                row("Q_NEW_V7", "New v7 question?"))), 2, 1, 1, 0);

        var after = snapshot();
        assertThat(after.get("question_versions")).hasSize(3).containsAll(legacy.get("question_versions"));
        assertThat(after.get("admin_audit_logs")).hasSize(3).containsAll(legacy.get("admin_audit_logs"));
        for (var version : after.get("question_versions")) {
            UUID id = (UUID) version.get("ID");
            if (!id.equals(legacyVersionId)) assertStoredV7(id);
        }
        for (var audit : after.get("admin_audit_logs")) {
            UUID id = (UUID) audit.get("ID");
            if (!id.equals(legacyAuditId)) assertStoredV7(id);
        }
        assertThat(questionService.get(original.id(), 1).versionId()).isEqualTo(legacyVersionId);
        assertThat(questionService.get(original.id(), 1).question()).isEqualTo(original.question());
        var current = questionService.get(original.id(), null);
        assertThat(current.internalId()).isEqualTo(questionId);
        assertThat(current.version()).isEqualTo(2);
        assertStoredV7(current.versionId());
    }

    private void assertStoredV7(UUID id) {
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
    }

    private void assertContent(QuestionResponse response, QuestionImportRequest expected, int version) {
        assertThat(response.id()).isEqualTo(expected.id());
        assertThat(response.version()).isEqualTo(version);
        assertThat(response.tier()).isEqualTo(expected.tier());
        assertThat(response.difficulty()).isEqualTo(expected.difficulty());
        assertThat(response.category()).isEqualTo(expected.category());
        assertThat(response.subcategory()).isEqualTo(expected.subcategory());
        assertThat(response.region()).isEqualTo(expected.region());
        assertThat(response.question()).isEqualTo(expected.question());
        assertThat(response.options()).isEqualTo(expected.options());
        assertThat(response.correctAnswer()).isEqualTo(expected.correctAnswer());
        assertThat(response.explanation()).isEqualTo(expected.explanation());
        assertThat(response.conceptKey()).isEqualTo(expected.conceptKey());
    }

    private void assertCounts(ImportReport report, int total, int created, int updated, int skipped) {
        assertThat(report.preview()).isFalse();
        assertThat(report.applied()).isTrue();
        assertThat(report.total()).isEqualTo(total);
        assertThat(report.created()).isEqualTo(created);
        assertThat(report.updated()).isEqualTo(updated);
        assertThat(report.skipped()).isEqualTo(skipped);
        assertThat(report.errors()).isEmpty();
    }

    private String equivalentText(String value) {
        return " \t" + Normalizer.normalize(value, Normalizer.Form.NFD).replace(" ", "\u00a0\n ") + "\n ";
    }

    private void assertSkipped(ImportReport report, int count) {
        assertThat(report.preview()).isFalse();
        assertThat(report.applied()).isTrue();
        assertThat(report.total()).isEqualTo(count);
        assertThat(report.created()).isZero();
        assertThat(report.updated()).isZero();
        assertThat(report.skipped()).isEqualTo(count);
        assertThat(report.errors()).isEmpty();
    }

    private void assertCatalogUnchanged(Map<String, List<Map<String, Object>>> before) {
        var after = snapshot();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions")) {
            assertThat(after.get(table)).as("stored rows in %s", table).isEqualTo(before.get(table));
        }
        assertThat(after.get("admin_audit_logs")).containsAll(before.get("admin_audit_logs"));
    }

    @ParameterizedTest(name = "invalid rows: {0}")
    @MethodSource("invalidRows")
    void rejectsWholeFileBeforeCreatingOrUpdatingRows(String name, List<QuestionImportRequest> invalid, String field) {
        seedActiveQuestion();
        var before = snapshot();
        var input = new java.util.ArrayList<QuestionImportRequest>();
        input.add(withCatalog(row("Q_A_NEW", "Valid new question?"), "NEW_CAT", "NEW_SUB"));
        input.add(withCatalog(row("Q_EXISTING", "Changed content?"), "CHANGED_CAT", "CHANGED_SUB"));
        input.addAll(invalid);

        var report = commit(input);

        assertThat(report.preview()).isFalse();
        assertThat(report.applied()).isFalse();
        assertThat(report.total()).isEqualTo(input.size());
        assertThat(report.created()).isZero();
        assertThat(report.updated()).isZero();
        assertThat(report.skipped()).isZero();
        assertThat(report.errors()).anySatisfy(error -> {
            assertThat(error.index()).isGreaterThanOrEqualTo(2);
            assertThat(error.field()).isEqualTo(field);
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidRows() {
        var duplicateOptions = new QuestionImportRequest("Q_Z_INVALID", 1, 1, "CAT", "SUB", "VN",
                "Invalid options?", Map.of("A", " same ", "B", "same", "C", "Three", "D", "Four"),
                "A", "Explanation", "valid.concept");
        return Stream.of(
                Arguments.of("blank question", List.of(row("Q_Z_INVALID", "  ")), "question"),
                Arguments.of("normalized duplicate ID", List.of(row(" Q_A_NEW ", "Duplicate source?")), "id"),
                Arguments.of("null item", Arrays.asList((QuestionImportRequest) null), "item"),
                Arguments.of("normalized duplicate options", List.of(duplicateOptions), "options.B"));
    }

    @ParameterizedTest(name = "invalid JSON: {0}")
    @MethodSource("invalidJson")
    void rejectsParserErrorsWithoutChangingCommittedRows(String name, String invalidSuffix) {
        seedActiveQuestion();
        var before = snapshot();
        String validRow = json.writeValueAsString(row("Q_A_NEW", "Valid first question?"));
        // A valid first row cannot be committed when a later row/token is invalid.
        byte[] input = ("[" + validRow + invalidSuffix).getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> importer.importJson(input, false, "commit-admin"))
                .isInstanceOf(AppException.class)
                .satisfies(error -> assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.INVALID_JSON));

        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidJson() {
        return Stream.of(
                Arguments.of("truncated later row", ",{\"id\":"),
                Arguments.of("duplicate JSON key", ",{\"id\":\"Q_X\",\"id\":\"Q_Y\"}]"),
                Arguments.of("unknown field", ",{\"unexpected\":true}]"),
                Arguments.of("trailing document", "] {}"),
                Arguments.of("string instead of integer", ",{\"tier\":\"1\"}]"),
                Arguments.of("fractional difficulty", ",{\"difficulty\":1.5}]"));
    }

    @Test
    void rejectsOversizedFileWithoutChangingCommittedRows() {
        seedActiveQuestion();
        var before = snapshot();

        assertThatThrownBy(() -> importer.importJson(new byte[10 * 1024 * 1024 + 1], false, "commit-admin"))
                .isInstanceOf(AppException.class)
                .satisfies(error -> assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.FILE_TOO_LARGE));

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void rollsBackFlushedCatalogQuestionAndVersionWritesWhenFinalAuditInsertFails() {
        seedActiveQuestion();
        var activationOnly = row("Q_A_ACTIVATE", "Existing draft question?");
        assertCreated(commit(List.of(activationOnly)), 1);
        jdbc.update("UPDATE questions SET status = 'DRAFT' WHERE source_id = ?", activationOnly.id());
        var before = snapshot();
        // This constraint exists only in the guarded disposable test database.
        // The service flushes question versions before attempting its audit insert.
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT test_reject_actor CHECK (actor_id <> 'rollback-admin')");
        try {
            var input = List.of(
                    activationOnly,
                    withCatalog(row("Q_A_NEW", "Valid new question?"), "NEW_CAT", "NEW_SUB"),
                    withCatalog(row("Q_EXISTING", "Changed content?"), "CHANGED_CAT", "CHANGED_SUB"));
            assertThatThrownBy(() -> importer.importJson(json.writeValueAsBytes(input), false, "rollback-admin"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("TEST_REJECT_ACTOR");

            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT test_reject_actor");
        }
    }

    private void seedActiveQuestion() {
        assertCreated(commit(List.of(row("Q_EXISTING", "Original committed content?"))), 1);
        jdbc.update("UPDATE questions SET status = 'ACTIVE' WHERE source_id = 'Q_EXISTING'");
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var data = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions", "admin_audit_logs")) {
            data.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return data;
    }

    private ImportReport commit(List<QuestionImportRequest> input) {
        return importer.importJson(json.writeValueAsBytes(input), false, "commit-admin");
    }

    private void assertCreated(ImportReport report, int count) {
        assertThat(report.preview()).isFalse();
        assertThat(report.applied()).isTrue();
        assertThat(report.total()).isEqualTo(count);
        assertThat(report.created()).isEqualTo(count);
        assertThat(report.updated()).isZero();
        assertThat(report.skipped()).isZero();
        assertThat(report.errors()).isEmpty();
    }

    private void assertAudit(int count, String... summaries) {
        assertThat(jdbc.queryForList("SELECT * FROM admin_audit_logs")).hasSize(count).allSatisfy(audit -> {
            assertThat(audit.get("ID")).isInstanceOf(UUID.class);
            assertThat(audit.get("ACTOR_ID")).isEqualTo("commit-admin");
            assertThat(audit.get("ACTION")).isEqualTo("QUESTION_IMPORT");
            assertThat(audit.get("TARGET_ID")).isNull();
            assertThat(((OffsetDateTime) audit.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
        });
        assertThat(jdbc.queryForList("SELECT summary FROM admin_audit_logs", String.class)).containsExactlyInAnyOrder(summaries);
    }

    private long count(String table) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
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
}

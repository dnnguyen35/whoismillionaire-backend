package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.dto.response.QuestionResponse;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class QuestionSearchIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:question-search-" + UUID.randomUUID();
    private final QuestionService service;
    private final QuestionImportService importer;
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();
    private Map<String, List<Map<String, Object>>> beforeSearch;

    @Autowired
    QuestionSearchIntegrationTest(QuestionService service, QuestionImportService importer, JdbcTemplate jdbc) {
        this.service = service;
        this.importer = importer;
        this.jdbc = jdbc;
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
        var initial = List.of(
                data("Q01", 1, 2, "CAT_A", "SHARED", "shared.topic", "Alpha 50%_\\ literal?"),
                data("Q02", 1, 1, "CAT_OLD", "LEGACY", "retired.topic", "Retired historical text?"),
                data("Q03", 3, 8, "CAT_B", "SHARED", "third.topic", "Beta hard question?"),
                data("Q04", 2, 4, "CAT_A", "SHARED", "fourth.topic", "Alpha draft question?"),
                data("Q05", 1, 1, "CAT_B", "SUB_C", "fifth.topic", "Wildcard lookalike 50xxYz?"));
        var created = importer.importJson(json.writeValueAsBytes(initial), false, "fixture-admin");
        assertThat(created.errors()).isEmpty();
        assertThat(created.created()).isEqualTo(5);
        var current = data("Q02", 2, 4, "CAT_A", "SUB_B", "shared.topic", "Alpha current question?");
        var updated = importer.importJson(json.writeValueAsBytes(List.of(current)), false, "fixture-admin");
        assertThat(updated.errors()).isEmpty();
        assertThat(updated.updated()).isEqualTo(1);
        jdbc.update("UPDATE questions SET status = 'ACTIVE' WHERE source_id IN ('Q01', 'Q02', 'Q05')");
        jdbc.update("UPDATE questions SET status = 'DISABLED' WHERE source_id = 'Q03'");
        jdbc.update("UPDATE questions SET status = 'DRAFT' WHERE source_id = 'Q04'");
        for (int index = 1; index <= 5; index++) {
            // Distinct current version timestamps exercise createdAt sorting independently of IDs.
            jdbc.update("UPDATE question_versions SET created_at = ? WHERE question_id = (SELECT id FROM questions WHERE source_id = ?)",
                    NOW.plusSeconds(index).atOffset(ZoneOffset.UTC), "Q0" + index);
        }
        jdbc.update("UPDATE question_versions SET created_at = ? WHERE version = 2",
                NOW.plusSeconds(60).atOffset(ZoneOffset.UTC));
        beforeSearch = snapshot();
    }

    @AfterEach
    void searchesDoNotWriteAnyRows() {
        if (beforeSearch != null) assertThat(snapshot()).isEqualTo(beforeSearch);
    }

    @Test
    void returnsOneCurrentVersionPerQuestionAsDetachedDtos() {
        var page = search(null, null, null, null, null, null, null);

        assertPage(page, 0, 20, 5, 1);
        assertIds(page, "Q01", "Q02", "Q03", "Q04", "Q05");
        assertThat(page.content()).allSatisfy(question -> {
            assertThat(question.version()).isEqualTo(question.id().equals("Q02") ? 2 : 1);
            assertThat(question.options()).hasSize(4).containsEntry("B", "3 lá");
            assertThat(question.internalId()).isPositive();
            assertThat(question.versionId()).isNotNull();
            assertThat(question.explanation()).isNotBlank();
        });
        assertThat(page.content().get(1)).isEqualTo(service.get("Q02", null));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_versions", Long.class)).isEqualTo(6);
    }

    @ParameterizedTest(name = "filter {0}")
    @MethodSource("filters")
    void appliesEachFilterAndCombinations(String name, String text, String category, String subcategory,
            String concept, Integer tier, Integer difficulty, QuestionStatus status, List<String> expectedIds) {
        var page = search(text, category, subcategory, concept, tier, difficulty, status);

        assertThat(page.content()).extracting(QuestionResponse::id).containsExactlyElementsOf(expectedIds);
        assertPage(page, 0, 20, expectedIds.size(), expectedIds.isEmpty() ? 0 : 1);
    }

    static Stream<Arguments> filters() {
        return Stream.of(
                Arguments.of("case-insensitive text", "aLpHa", null, null, null, null, null, null, List.of("Q01", "Q02", "Q04")),
                Arguments.of("category", null, "CAT_A", null, null, null, null, null, List.of("Q01", "Q02", "Q04")),
                Arguments.of("subcategory across categories", null, null, "SHARED", null, null, null, null, List.of("Q01", "Q03", "Q04")),
                Arguments.of("category plus subcategory", null, "CAT_B", "SHARED", null, null, null, null, List.of("Q03")),
                Arguments.of("shared concept", null, null, null, "shared.topic", null, null, null, List.of("Q01", "Q02")),
                Arguments.of("tier", null, null, null, null, 2, null, null, List.of("Q02", "Q04")),
                Arguments.of("difficulty", null, null, null, null, null, 4, null, List.of("Q02", "Q04")),
                Arguments.of("active", null, null, null, null, null, null, QuestionStatus.ACTIVE, List.of("Q01", "Q02", "Q05")),
                Arguments.of("disabled", null, null, null, null, null, null, QuestionStatus.DISABLED, List.of("Q03")),
                Arguments.of("draft", null, null, null, null, null, null, QuestionStatus.DRAFT, List.of("Q04")),
                Arguments.of("all filters", "current", "CAT_A", "SUB_B", "shared.topic", 2, 4, QuestionStatus.ACTIVE, List.of("Q02")),
                Arguments.of("contradictory filters", null, "CAT_B", "SUB_B", null, null, null, null, List.of()),
                Arguments.of("tier and difficulty mismatch", null, null, null, null, 1, 8, null, List.of()),
                Arguments.of("unknown category", null, "UNKNOWN", null, null, null, null, null, List.of()),
                Arguments.of("historical text", "Retired", null, null, null, null, null, null, List.of()),
                Arguments.of("historical category", null, "CAT_OLD", null, null, null, null, null, List.of()),
                Arguments.of("historical subcategory", null, null, "LEGACY", null, null, null, null, List.of()),
                Arguments.of("historical concept", null, null, null, "retired.topic", null, null, null, List.of()),
                Arguments.of("historical tier and current category", null, "CAT_A", "SUB_B", null, 1, 1, null, List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "_", "\\", "50%_\\"})
    void treatsLikeWildcardsAndEscapeCharacterAsLiteralText(String text) {
        assertIds(search(text, null, null, null, null, null, null), "Q01");
    }

    @Test
    void quotedSqlLikeTextDoesNotBroadenSearch() {
        assertIds(search("' OR 1=1 --", null, null, null, null, null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void blankTextDoesNotFilterQuestions(String text) {
        assertIds(search(text, null, null, null, null, null, null), "Q01", "Q02", "Q03", "Q04", "Q05");
    }

    @ParameterizedTest
    @CsvSource({
            "sourceId,asc,Q01 Q02 Q03 Q04 Q05", "sourceId,desc,Q05 Q04 Q03 Q02 Q01",
            "tier,asc,Q01 Q05 Q02 Q04 Q03", "tier,desc,Q03 Q02 Q04 Q01 Q05",
            "difficulty,asc,Q05 Q01 Q02 Q04 Q03", "difficulty,desc,Q03 Q02 Q04 Q01 Q05",
            "createdAt,asc,Q01 Q03 Q04 Q05 Q02", "createdAt,desc,Q02 Q05 Q04 Q03 Q01"})
    void sortsByEveryAllowedFieldWithStableSourceIdTies(String sort, String direction, String expected) {
        assertIds(service.search(null, null, null, null, null, null, null, 0, 20, sort, direction), expected.split(" "));
    }

    @Test
    void paginationHasAccurateTotalsNoOverlapAndStableTies() {
        var ids = new ArrayList<String>();
        var expectedPages = List.of(List.of("Q05", "Q01"), List.of("Q02", "Q04"), List.of("Q03"));
        for (int index = 0; index < 3; index++) {
            var page = service.search(null, null, null, null, null, null, null, index, 2, "difficulty", "asc");
            assertPage(page, index, 2, 5, 3);
            assertThat(page.content()).extracting(QuestionResponse::id).containsExactlyElementsOf(expectedPages.get(index));
            ids.addAll(page.content().stream().map(QuestionResponse::id).toList());
        }
        assertThat(ids).hasSize(5).doesNotHaveDuplicates();
        var beyond = service.search(null, null, null, null, null, null, null, 3, 2, "difficulty", "asc");
        assertPage(beyond, 3, 2, 5, 3);
        assertThat(beyond.content()).isEmpty();
    }

    @Test
    void filteredTotalsAndMaximumPageSizeUseCurrentVersionsOnly() {
        var page = service.search("Alpha", "CAT_A", null, null, null, null, null, 1, 2, "sourceId", "asc");
        assertPage(page, 1, 2, 3, 2);
        assertIds(page, "Q04");
        var max = service.search(null, null, null, null, null, null, null, 0, 100, "sourceId", "asc");
        assertPage(max, 0, 100, 5, 1);
        assertThat(max.content()).hasSize(5);
    }

    private PageResponse<QuestionResponse> search(String text, String category, String subcategory,
            String concept, Integer tier, Integer difficulty, QuestionStatus status) {
        return service.search(text, category, subcategory, concept, tier, difficulty, status, 0, 20, "sourceId", "asc");
    }

    private void assertIds(PageResponse<QuestionResponse> page, String... expected) {
        assertThat(page.content()).extracting(QuestionResponse::id).containsExactly(expected);
    }

    private void assertPage(PageResponse<QuestionResponse> page, int number, int size, long total, int pages) {
        assertThat(page.page()).isEqualTo(number);
        assertThat(page.size()).isEqualTo(size);
        assertThat(page.totalElements()).isEqualTo(total);
        assertThat(page.totalPages()).isEqualTo(pages);
    }

    private QuestionImportRequest data(String id, int tier, int difficulty, String category,
            String subcategory, String concept, String text) {
        var original = row(id, text);
        return new QuestionImportRequest(id, tier, difficulty, category, subcategory, original.region(),
                text, original.options(), original.correctAnswer(), original.explanation(), concept);
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions", "admin_audit_logs")) {
            rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return rows;
    }
}

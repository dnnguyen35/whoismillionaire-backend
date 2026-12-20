package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;

class QuestionImportValidatorTest {
    private final QuestionImportValidator validator = new QuestionImportValidator();

    @Test
    void validatesSyntheticQuestionArray() throws IOException {
        try (var input = getClass().getResourceAsStream("/fixtures/question-import-sample.json")) {
            List<QuestionImportRequest> rows = JsonMapper.builder().build()
                    .readerForListOf(QuestionImportRequest.class).readValue(input);
            assertThat(rows).hasSize(3);
            assertThat(validator.validate(rows)).isEmpty();
        }
    }

    @Test
    void allowsSharedConceptAcrossDifferentSourceIds() {
        assertThat(validator.validate(List.of(row(), row("Q00002", "Một câu hỏi khác?")))).isEmpty();
    }

    @Test
    void rejectsDuplicateSourceIdsAfterWhitespaceNormalization() {
        var errors = validator.validate(List.of(row(), row(" Q00001 ", "Một câu hỏi khác?")));
        assertThat(errors).anySatisfy(e -> {
            assertThat(e.index()).isEqualTo(1);
            assertThat(e.field()).isEqualTo("id");
        });
    }

    @Test
    void reportsErrorsFromEntireFile() {
        var errors = validator.validate(List.of(row("", ""), row("Q2", " ")));
        assertThat(errors).anyMatch(e -> e.index() == 0).anyMatch(e -> e.index() == 1);
    }

    @Test
    void rejectsMissingExtraEmptyAndEquivalentOptions() {
        var q = row();
        for (Map<String, String> options : List.of(
                Map.of("A", "a", "B", "b", "C", "c"),
                Map.of("A", "a", "B", "b", "C", "c", "D", "d", "E", "e"),
                Map.of("A", " ", "B", "b", "C", "c", "D", "d"),
                Map.of("A", "hai  lá", "B", " HAI\tLÁ ", "C", "c", "D", "d"))) {
            assertThat(validator.validate(List.of(copy(q, q.tier(), q.difficulty(), options, "B", q.conceptKey()))))
                    .anyMatch(e -> e.field().startsWith("options"));
        }
        var nullOption = new HashMap<>(q.options());
        nullOption.put("A", null);
        assertThat(validator.validate(List.of(copy(q, 1, 1, nullOption, "B", q.conceptKey())))).isNotEmpty();
    }

    @ParameterizedTest
    @CsvSource({"1,1,true", "1,3,true", "1,4,false", "2,3,false", "2,4,true",
            "2,6,true", "2,7,false", "3,6,false", "3,7,true", "3,10,true", "3,11,false", "4,8,false", "1,-1,false"})
    void validatesTierDifficultyBoundaries(int tier, int difficulty, boolean valid) {
        var q = row();
        var errors = validator.validate(List.of(copy(q, tier, difficulty, q.options(), "B", q.conceptKey())));
        assertThat(errors.isEmpty()).isEqualTo(valid);
    }

    @Test
    void rejectsNullTierAnswerAndMalformedConcept() {
        var q = row();
        var errors = validator.validate(List.of(copy(q, null, 1, q.options(), "E", "Invalid..key")));
        assertThat(errors).extracting(e -> e.field()).contains("difficulty", "correctAnswer", "conceptKey");
    }

    @Test
    void rejectsNullEmptyOversizedAndNullEntries() {
        assertThat(validator.validate(null)).isNotEmpty();
        assertThat(validator.validate(List.of())).isNotEmpty();
        var nullRows = new ArrayList<QuestionImportRequest>();
        nullRows.add(null);
        assertThat(validator.validate(nullRows)).anyMatch(e -> e.field().equals("item"));
        assertThat(validator.validate(java.util.Collections.nCopies(10001, row()))).hasSize(1);
    }

    @Test
    void normalizesUnicodeAndWhitespaceConsistently() {
        assertThat(QuestionImportValidator.normalize("  hai\u00a0\t la\u0301 \n"))
                .isEqualTo("hai lá");
        assertThat(validator.normalized(row()).options().keySet()).containsExactly("A", "B", "C", "D");
    }

    private QuestionImportRequest copy(QuestionImportRequest q, Integer tier, Integer difficulty,
            Map<String, String> options, String answer, String concept) {
        return new QuestionImportRequest(q.id(), tier, difficulty, q.category(), q.subcategory(),
                q.region(), q.question(), options, answer, q.explanation(), concept);
    }
}

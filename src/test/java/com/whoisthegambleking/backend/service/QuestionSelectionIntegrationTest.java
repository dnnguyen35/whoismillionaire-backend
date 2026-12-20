package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Committed fixtures and no test transaction: selection must own lazy-tier initialization. */
class QuestionSelectionIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private QuestionSelectionService selection;
    @Autowired private GameRuleVersionService ruleVersions;
    private final List<Long> questions = new ArrayList<>();
    private final List<Long> subcategories = new ArrayList<>();
    private final List<UUID> ruleIds = new ArrayList<>();
    private Long category;
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private long subcategory(String code) {
        if (category == null) {
            jdbc.update("INSERT INTO categories(code) VALUES ('F21_SELECTION')");
            category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F21_SELECTION'", Long.class);
        }
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,?)", category, code);
        long id = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=? AND code=?", Long.class, category, code);
        subcategories.add(id);
        return id;
    }

    private QuestionSelectionCandidate question(int tier, int difficulty, long subcategory, String concept, String status) {
        String source = "F21_SELECTION_" + questions.size();
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,?,1,?,?)",
                source, status, timestamp, timestamp);
        long id = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
        questions.add(id);
        return version(id, 1, tier, difficulty, subcategory, concept);
    }

    private QuestionSelectionCandidate version(long question, int number, int tier, int difficulty, long subcategory, String concept) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,?,?,?,?,'VN','Fixture question','First','Second','Third','Fourth','A','Fixture explanation',?,?,?)
                """, id, question, number, tier, difficulty, category, subcategory, concept, "a".repeat(64), timestamp);
        return new QuestionSelectionCandidate(question, id, tier, difficulty, subcategory, concept);
    }

    private UUID rule(int first, int second, int third, int cap) {
        var request = new GameRuleRequest(List.of(new GameRuleRequest.Tier(first, 30),
                new GameRuleRequest.Tier(second, 45), new GameRuleRequest.Tier(third, 60)),
                IntStream.rangeClosed(1, first + second + third)
                        .mapToObj(number -> new GameRuleRequest.Level(number * 100L, false)).toList(),
                10, 86400, true, true, true, cap);
        UUID id = ruleVersions.create(request);
        ruleIds.add(id);
        return id;
    }

    @AfterEach void removeOnlyCommittedSelectionFixtures() {
        for (long id : questions) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", id);
            jdbc.update("DELETE FROM questions WHERE id=?", id);
        }
        for (long id : subcategories) jdbc.update("DELETE FROM subcategories WHERE id=?", id);
        if (category != null) jdbc.update("DELETE FROM categories WHERE id=?", category);
        for (UUID id : ruleIds) {
            jdbc.update("DELETE FROM game_rule_levels WHERE rule_set_id=?", id);
            jdbc.update("DELETE FROM game_rule_tiers WHERE rule_set_id=?", id);
            jdbc.update("DELETE FROM game_rule_sets WHERE id=?", id);
        }
    }

    @Test void savedCustomQuotasSelectCurrentActiveVersionsInDifficultyOrderWithoutWrites() {
        long first = subcategory("FIRST"); long second = subcategory("SECOND");
        long third = subcategory("THIRD"); long fourth = subcategory("FOURTH");
        var easyHigh = question(1, 3, first, "easy_high", "ACTIVE");
        var easyLow = question(1, 1, second, "easy_low", "ACTIVE");
        var old = question(2, 4, third, "historical", "ACTIVE");
        var current = version(old.questionId(), 2, 2, 6, third, "current");
        jdbc.update("UPDATE questions SET current_version=2 WHERE id=?", old.questionId());
        var hard = question(3, 8, fourth, "hard", "ACTIVE");
        question(1, 2, fourth, "draft", "DRAFT");
        question(2, 5, first, "disabled", "DISABLED");
        UUID id = rule(2, 1, 1, 1);
        var before = snapshot();
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var result = selection.select(id);
        assertThat(result).containsExactly(easyLow, easyHigh, current, hard);
        assertThat(result).extracting(QuestionSelectionCandidate::questionId).doesNotHaveDuplicates();
        assertThat(result).extracting(QuestionSelectionCandidate::subcategoryId).doesNotHaveDuplicates();
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void zeroCountTiersAndSavedCapTwoWorkWithoutAClassicFifteenQuestionRule() {
        long shared = subcategory("SHARED");
        var high = question(3, 8, shared, "hard_high", "ACTIVE");
        var low = question(3, 7, shared, "hard_low", "ACTIVE");
        UUID id = rule(0, 0, 2, 2);
        var before = snapshot();
        assertThat(selection.select(id)).containsExactly(low, high);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void savedGlobalCapCanMakeOtherwiseSufficientTierCountsUnselectableWithoutWrites() {
        long shared = subcategory("SHARED");
        question(1, 1, shared, "easy", "ACTIVE");
        question(2, 4, shared, "medium", "ACTIVE");
        UUID id = rule(1, 1, 0, 1);
        var before = snapshot();
        var failure = catchThrowableOfType(AppException.class, () -> selection.select(id));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_QUESTIONS);
        assertThat(snapshot()).isEqualTo(before);
    }
}

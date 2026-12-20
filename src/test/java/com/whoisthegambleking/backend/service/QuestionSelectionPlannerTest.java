package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class QuestionSelectionPlannerTest {
    // These UUIDs are deterministic metadata fixtures, never persisted IDs.
    private QuestionSelectionCandidate candidate(long id, int tier, int difficulty, long subcategory, String concept) {
        return new QuestionSelectionCandidate(id, new UUID(0, id), tier, difficulty, subcategory, concept);
    }

    private RandomGenerator noShuffle() {
        return new RandomGenerator() {
            @Override public long nextLong() { return 0; }
            @Override public int nextInt(int bound) { return bound - 1; }
        };
    }

    private void error(Runnable action, ErrorCode expected) {
        var exception = catchThrowableOfType(AppException.class, action::run);
        assertThat(exception).isNotNull();
        assertThat(exception.getErrorCode()).isEqualTo(expected);
        assertThat(exception.getMessage()).isEqualTo(expected.getMessage());
    }

    @Test void classicRunMeetsTierQuotasGlobalCapUniquenessAndAscendingAvailableDifficultyReproducibly() {
        var pool = new ArrayList<QuestionSelectionCandidate>();
        for (int tier = 1; tier <= 3; tier++) {
            for (int index = 0; index < 6; index++) {
                int difficulty = tier == 3 ? 7 + index % 2 : (tier - 1) * 3 + 1 + index % 3;
                pool.add(candidate(tier * 100L + index, tier, difficulty, tier * 10L + index / 2, "concept_" + tier + "_" + index));
            }
        }
        var original = List.copyOf(pool); var quotas = new ArrayList<>(List.of(5, 5, 5));
        var result = new QuestionSelectionPlanner(new Random(42)).select(pool, quotas, 2);
        assertThat(result).hasSize(15);
        assertThat(pool).containsAll(result);
        assertThat(result).extracting(QuestionSelectionCandidate::questionId).doesNotHaveDuplicates();
        assertThat(result).extracting(QuestionSelectionCandidate::versionId).doesNotHaveDuplicates();
        assertThat(result).extracting(QuestionSelectionCandidate::conceptKey).doesNotHaveDuplicates();
        assertThat(result).extracting(QuestionSelectionCandidate::tier).isSorted();
        for (int tier = 1; tier <= 3; tier++) {
            int current = tier;
            var selectedTier = result.stream().filter(q -> q.tier() == current).toList();
            assertThat(selectedTier).hasSize(5);
            assertThat(selectedTier).extracting(QuestionSelectionCandidate::difficulty).isSorted();
        }
        assertThat(result.stream().collect(Collectors.groupingBy(QuestionSelectionCandidate::subcategoryId, Collectors.counting())).values())
                .allMatch(count -> count <= 2);
        assertThat(new QuestionSelectionPlanner(new Random(42)).select(pool, quotas, 2)).isEqualTo(result);
        assertThat(pool).isEqualTo(original); assertThat(quotas).containsExactly(5, 5, 5);
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test void configurableCapAndCountAllowZeroTiersWithoutReusingSearchState() {
        var pool = List.of(candidate(1, 3, 8, 10, "one"), candidate(2, 3, 7, 10, "two"),
                candidate(3, 3, 8, 11, "three"), candidate(4, 3, 7, 12, "four"));
        var planner = new QuestionSelectionPlanner(noShuffle());
        var normal = planner.select(pool, List.of(0, 0, 3), 2);
        assertThat(normal).extracting(QuestionSelectionCandidate::questionId).containsExactlyInAnyOrder(1L, 2L, 3L);
        var stricter = planner.select(pool, List.of(0, 0, 3), 1);
        assertThat(stricter).extracting(QuestionSelectionCandidate::questionId).containsExactlyInAnyOrder(1L, 3L, 4L);
        assertThat(normal).extracting(QuestionSelectionCandidate::questionId).containsExactlyInAnyOrder(1L, 2L, 3L);
    }

    @Test void backtracksWhenAnEarlyTierWouldConsumeALaterTiersOnlyConcept() {
        var pool = List.of(candidate(1, 1, 1, 1, "shared"), candidate(2, 1, 2, 2, "alternative"), candidate(3, 2, 4, 3, "shared"));
        var result = new QuestionSelectionPlanner(noShuffle()).select(pool, List.of(1, 1, 0), 2);
        assertThat(result).extracting(QuestionSelectionCandidate::questionId).containsExactly(2L, 3L);
    }

    @Test void subcategoryCapAppliesAcrossTiersAndRestoresCountsDuringBacktracking() {
        var pool = List.of(candidate(1, 1, 1, 7, "first"), candidate(2, 1, 2, 8, "second"), candidate(3, 2, 4, 7, "third"));
        var result = new QuestionSelectionPlanner(noShuffle()).select(pool, List.of(1, 1, 0), 1);
        assertThat(result).extracting(QuestionSelectionCandidate::questionId).containsExactly(2L, 3L);
        assertThat(result).extracting(QuestionSelectionCandidate::subcategoryId).containsExactly(8L, 7L);
    }

    @ParameterizedTest @ValueSource(strings = {"question", "version", "concept"})
    void distinctSelectionCannotReuseQuestionVersionOrConceptIdentity(String identity) {
        var first = candidate(1, 1, 1, 1, "first");
        var second = new QuestionSelectionCandidate(identity.equals("question") ? 1 : 2,
                identity.equals("version") ? first.versionId() : new UUID(0, 2), 1, 2, 2,
                identity.equals("concept") ? "first" : "second");
        error(() -> new QuestionSelectionPlanner(noShuffle()).select(List.of(first, second), List.of(2, 0, 0), 2),
                ErrorCode.INSUFFICIENT_QUESTIONS);
    }

    @Test void obviousMissingTierReturnsShortageInsteadOfTakingFromAnotherTier() {
        error(() -> new QuestionSelectionPlanner(noShuffle()).select(List.of(candidate(1, 2, 4, 1, "one")), List.of(1, 0, 0), 2),
                ErrorCode.INSUFFICIENT_QUESTIONS);
    }

    @Test void insufficientSubcategoryDiversityDoesNotSilentlyRelaxTheCap() {
        var pool = List.of(candidate(1, 1, 1, 1, "one"), candidate(2, 1, 2, 1, "two"));
        error(() -> new QuestionSelectionPlanner(noShuffle()).select(pool, List.of(2, 0, 0), 1), ErrorCode.INSUFFICIENT_QUESTIONS);
    }

    @Test void maximumPoolRunAndCapBoundsAreSupportedWithBoundedRecursion() {
        var pool = IntStream.rangeClosed(1, QuestionSelectionPlanner.MAX_CANDIDATES)
                .mapToObj(id -> candidate(id, 1, id % 3 + 1, 1, "concept_" + id)).toList();
        var result = new QuestionSelectionPlanner(new Random(7)).select(pool, List.of(100, 0, 0), 100);
        assertThat(result).hasSize(100);
        assertThat(result).extracting(QuestionSelectionCandidate::questionId).doesNotHaveDuplicates();
        assertThat(result).extracting(QuestionSelectionCandidate::difficulty).isSorted();
    }

    @ParameterizedTest @ValueSource(strings = {"quota-shape", "quota-negative", "quota-null", "zero-total", "oversized-total",
            "no-pool", "zero-cap", "oversized-cap"})
    void invalidSelectionParametersFailBeforeSearching(String scenario) {
        List<QuestionSelectionCandidate> pool = List.of(candidate(1, 1, 1, 1, "one"));
        List<Integer> quotas = List.of(1, 0, 0); int cap = 2;
        switch (scenario) {
            case "quota-shape" -> quotas = List.of(1, 0);
            case "quota-negative" -> quotas = List.of(-1, 1, 0);
            case "quota-null" -> quotas = null;
            case "zero-total" -> quotas = List.of(0, 0, 0);
            case "oversized-total" -> quotas = List.of(100, 1, 0);
            case "no-pool" -> pool = null;
            case "zero-cap" -> cap = 0;
            case "oversized-cap" -> cap = 101;
            default -> throw new AssertionError(scenario);
        }
        var inputPool = pool; var inputQuotas = quotas; int inputCap = cap;
        error(() -> new QuestionSelectionPlanner(noShuffle()).select(inputPool, inputQuotas, inputCap), ErrorCode.INVALID_REQUEST);
    }

    @ParameterizedTest @ValueSource(strings = {"null", "tier-difficulty", "missing-version", "blank-concept"})
    void corruptedCandidateMetadataFailsClosedWithoutEchoingIt(String scenario) {
        var candidate = switch (scenario) {
            case "null" -> null;
            case "tier-difficulty" -> candidate(1, 1, 7, 1, "private_fixture");
            case "missing-version" -> new QuestionSelectionCandidate(1, null, 1, 1, 1, "private_fixture");
            case "blank-concept" -> candidate(1, 1, 1, 1, " ");
            default -> throw new AssertionError(scenario);
        };
        error(() -> new QuestionSelectionPlanner(noShuffle()).select(Arrays.asList(candidate), List.of(1, 0, 0), 2), ErrorCode.INTERNAL_ERROR);
    }

    @Test void oversizedPoolIsUnavailableRatherThanAFalseShortageOrSilentTruncation() {
        var pool = Collections.nCopies(QuestionSelectionPlanner.MAX_CANDIDATES + 1, candidate(1, 1, 1, 1, "one"));
        error(() -> new QuestionSelectionPlanner(noShuffle()).select(pool, List.of(1, 0, 0), 2), ErrorCode.QUESTION_SELECTION_UNAVAILABLE);
    }

    @Test void deterministicBudgetExhaustionOnFeasiblePoolDoesNotClaimShortageOrLeakState() {
        var pool = new ArrayList<QuestionSelectionCandidate>();
        for (int id = 1; id <= 500; id++) pool.add(candidate(id, 1, 1, id, "reserved"));
        for (int id = 501; id <= 508; id++) pool.add(candidate(id, 1, 2, id, "free_" + id));
        pool.add(candidate(509, 2, 4, 509, "reserved"));
        var planner = new QuestionSelectionPlanner(noShuffle());
        error(() -> planner.select(pool, List.of(8, 1, 0), 2), ErrorCode.QUESTION_SELECTION_UNAVAILABLE);
        // Eight free tier-1 concepts plus the reserved tier-2 concept are a known solution.
        var result = planner.select(pool.subList(500, pool.size()), List.of(8, 1, 0), 2);
        assertThat(result).hasSize(9);
        assertThat(result).extracting(QuestionSelectionCandidate::conceptKey).doesNotHaveDuplicates();
        assertThat(result).extracting(QuestionSelectionCandidate::questionId)
                .containsExactly(501L, 502L, 503L, 504L, 505L, 506L, 507L, 508L, 509L);
    }
}

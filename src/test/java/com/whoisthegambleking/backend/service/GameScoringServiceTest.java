package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest.Level;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest.Tier;
import com.whoisthegambleking.backend.entity.GameRuleLevel;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.GameScoringService.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Scoring policy only: no Spring context, database, network or record-accessor tests. */
class GameScoringServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final GameScoringService scoring = new GameScoringService();
    private final GameRuleSet rules = rules(List.of(new Level(10L, false), new Level(25L, true),
            new Level(100L, false), new Level(500L, true), new Level(1000L, false), new Level(Long.MAX_VALUE, false)));

    private GameRuleSet rules(List<Level> levels) {
        var definition = new GameRuleRequest(List.of(new Tier(levels.size(), 30), new Tier(0, 45), new Tier(0, 60)),
                levels, 10, 86400, true, true, true);
        new GameRuleValidationService().validate(definition);
        return new GameRuleSet(definition, NOW);
    }

    @Test void correctOrdinaryQuestionReachesItsTotalInsteadOfSummingEarlierLevels() {
        assertThat(scoring.calculate(rules, 3, true)).isEqualTo(new Result(100, 25, false, false));
    }

    @Test void correctBeforeAnyGuaranteeDoesNotEarnAFutureMilestone() {
        assertThat(scoring.calculate(rules, 1, true)).isEqualTo(new Result(10, 0, false, false));
    }

    @Test void correctlyAnsweringMilestoneEarnsThatGuaranteeImmediately() {
        assertThat(scoring.calculate(rules, 2, true)).isEqualTo(new Result(25, 25, false, false));
    }

    @Test void wrongBeforeAnyGuaranteeFinishesAtZeroWithoutAWin() {
        assertThat(scoring.calculate(rules, 1, false)).isEqualTo(new Result(0, 0, true, false));
    }

    @Test void wrongOnFirstMilestoneDoesNotEarnThatMilestone() {
        assertThat(scoring.calculate(rules, 2, false)).isEqualTo(new Result(0, 0, true, false));
    }

    @Test void wrongAfterMultipleGuaranteesFallsBackToTheLatestReachedOne() {
        assertThat(scoring.calculate(rules, 5, false)).isEqualTo(new Result(500, 500, true, false));
    }

    @Test void wrongOnLaterMilestoneKeepsThePreviousGuarantee() {
        assertThat(scoring.calculate(rules, 4, false)).isEqualTo(new Result(25, 25, true, false));
    }

    @Test void correctFinalUsesConfiguredCountAndFullLongTotalWithoutOverflowOrForcedGuarantee() {
        assertThat(scoring.calculate(rules, 6, true)).isEqualTo(new Result(Long.MAX_VALUE, 500, true, true));
    }

    @Test void wrongFinalIsALossAtThePreviousGuarantee() {
        assertThat(scoring.calculate(rules, 6, false)).isEqualTo(new Result(500, 500, true, false));
    }

    @Test void singleQuestionRuleCanWinImmediatelyWithoutAGuaranteedLevel() {
        var single = rules(List.of(new Level(77L, false)));
        assertThat(scoring.calculate(single, 1, true)).isEqualTo(new Result(77, 0, true, true));
    }

    @ParameterizedTest @ValueSource(ints = {0, 7})
    void questionOutsideSavedRuleIsInvalid(int number) {
        error(() -> scoring.calculate(rules, number, true), ErrorCode.INVALID_REQUEST);
    }

    @Test void missingSavedRuleCannotProduceAPayout() {
        error(() -> scoring.calculate(null, 1, false), ErrorCode.INTERNAL_ERROR);
    }

    @Test void incompleteSavedLadderCannotProduceAPayout() {
        var incomplete = mock(GameRuleSet.class);
        when(incomplete.getQuestionCount()).thenReturn(2);
        when(incomplete.getLevels()).thenReturn(List.of());
        error(() -> scoring.calculate(incomplete, 1, true), ErrorCode.INTERNAL_ERROR);
    }

    @Test void misorderedReachedMetadataCannotGuessAPayout() {
        var corrupted = mock(GameRuleSet.class);
        var level = mock(GameRuleLevel.class);
        when(corrupted.getQuestionCount()).thenReturn(1);
        when(corrupted.getLevels()).thenReturn(List.of(level));
        when(level.getQuestionNumber()).thenReturn(2);
        error(() -> scoring.calculate(corrupted, 1, false), ErrorCode.INTERNAL_ERROR);
    }

    private void error(Runnable action, ErrorCode expected) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(expected);
        assertThat(failure.getStatus()).isEqualTo(expected.getStatus());
    }
}

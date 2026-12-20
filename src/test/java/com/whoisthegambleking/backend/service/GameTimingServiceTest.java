package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameTimingService.Action;
import com.whoisthegambleking.backend.service.GameTimingService.Decision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Pure decision/state-preservation tests; no Spring context, database or scheduler. */
class GameTimingServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T04:00:00.123456Z"), ZoneOffset.UTC);
    private static final Instant NOW = CLOCK.instant();
    private final GameTimingService timing = new GameTimingService();

    private GameSession created(boolean timed, int inactivitySeconds) {
        var definition = new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, inactivitySeconds, true, true, true);
        new GameRuleValidationService().validate(definition);
        return new GameSession(new Player("Timing fixture", AvatarCode.AVATAR_01, NOW),
                new GameRuleSet(definition, NOW), timed, new UUID(0, 1),
                List.of(new QuestionSelectionCandidate(1, new UUID(0, 2), 1, 1, 1, "first"),
                        new QuestionSelectionCandidate(2, new UUID(0, 3), 1, 2, 1, "second")), NOW);
    }

    private GameSession presenting(boolean timed) {
        var game = created(timed, 86400);
        game.present(1, NOW.plusSeconds(5), NOW.plusSeconds(15));
        return game;
    }

    private GameSession answering(boolean timed, int inactivitySeconds) {
        var game = created(timed, inactivitySeconds);
        game.present(1, NOW.plusSeconds(5), NOW.plusSeconds(15));
        game.startAnswering(NOW.plusSeconds(7), timed ? NOW.plusSeconds(37) : null);
        return game;
    }

    private GameSession between(boolean timed, int inactivitySeconds) {
        var game = answering(timed, inactivitySeconds);
        game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 100L, 0L, false, NOW.plusSeconds(10)));
        return game;
    }

    private List<Object> state(GameSession game) {
        return Arrays.asList(game.getPhase(), game.getCurrentQuestionNumber(), game.getCreatedAt(), game.getActivePlayerId(),
                game.isTimerEnabled(), game.getPresentedAt(), game.getPresentationExpiresAt(), game.getAnswerStartedAt(),
                game.getExpiresAt(), game.getLastAnsweredAt(), game.getScore(), game.getGuaranteedScore(),
                game.getResult(), game.getFinishedAt(), game.getRevision());
    }

    private Decision decide(GameSession game, Instant now) {
        var before = state(game);
        var result = timing.decide(game, now);
        assertThat(state(game)).isEqualTo(before);
        return result;
    }

    private void noEvent(GameSession game, Instant now) {
        assertThat(decide(game, now)).isEqualTo(new Decision(Action.NONE, null));
    }

    @Test void createdRunDoesNotStartAnyClockBeforeExplicitOpenEvenAfterSeveralDays() {
        noEvent(created(true, 86400), NOW.plusSeconds(300000));
    }

    @Test void finishedRunCannotProduceAnotherTimeoutOrInactivityDecision() {
        var game = answering(true, 86400);
        game.applyAnswer(new GameAnswer(game, "B", "A", GameAnswerOutcome.WRONG, 0L, 0L, false, NOW.plusSeconds(10)));
        noEvent(game, NOW.plusSeconds(300000));
    }

    @Test void legacyReleasedCreatedRunIsIgnored() {
        var game = created(true, 86400);
        ReflectionTestUtils.setField(game, "activePlayerId", null);
        noEvent(game, NOW.plusSeconds(300000));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void presentationActivatesAtExactSavedEndAndNotImmediatelyBefore(boolean atEnd) {
        var end = NOW.plusSeconds(15);
        assertThat(decide(presenting(true), atEnd ? end : end.minusNanos(1)))
                .isEqualTo(atEnd ? new Decision(Action.START_ANSWERING, end) : new Decision(Action.NONE, null));
    }

    @Test void lateTimedPresentationRequiresActivationAtOriginalEndThenTimeoutAtOriginalDerivedDeadline() {
        var game = presenting(true); var processedAt = NOW.plusSeconds(100);
        var activation = decide(game, processedAt);
        assertThat(activation).isEqualTo(new Decision(Action.START_ANSWERING, NOW.plusSeconds(15)));
        // Simulate the future caller's existing activation method, then reevaluate with the SAME server now.
        var deadline = activation.effectiveAt().plusSeconds(game.getRuleSet().getTiers().getFirst().getAnswerSeconds());
        game.startAnswering(activation.effectiveAt(), deadline);
        assertThat(decide(game, processedAt)).isEqualTo(new Decision(Action.TIMEOUT, NOW.plusSeconds(45)));
        assertThat(game.getScore()).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void activeTimedAnswerExpiresAtExactDeadlineAndNotImmediatelyBefore(boolean atEnd) {
        var end = NOW.plusSeconds(37);
        assertThat(decide(answering(true, 86400), atEnd ? end : end.minusNanos(1)))
                .isEqualTo(atEnd ? new Decision(Action.TIMEOUT, end) : new Decision(Action.NONE, null));
    }

    @Test void lateUntimedPresentationActivatesWithoutAnAnswerTimeoutOrInactivityLimit() {
        var game = presenting(false); var processedAt = NOW.plusSeconds(172800);
        var activation = decide(game, processedAt);
        assertThat(activation).isEqualTo(new Decision(Action.START_ANSWERING, NOW.plusSeconds(15)));
        game.startAnswering(activation.effectiveAt(), null);
        noEvent(game, processedAt);
        assertThat(game.getExpiresAt()).isNull();
    }

    @Test void untimedActiveQuestionIgnoresEvenTheShortestConfiguredBetweenQuestionLimit() {
        noEvent(answering(false, 1), NOW.plusSeconds(300000));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void defaultInactivityStartsFromLastAnswerAndExpiresAtEqualityInUntimedRun(boolean atEnd) {
        var end = NOW.plusSeconds(10 + 86400);
        assertThat(decide(between(false, 86400), atEnd ? end : end.minusNanos(1)))
                .isEqualTo(atEnd ? new Decision(Action.INACTIVITY, end) : new Decision(Action.NONE, null));
    }

    @Test void customSavedInactivityIsUsedForTimedRunWithoutResettingOrUsingCreationTime() {
        var game = between(true, 120);
        noEvent(game, NOW.plusSeconds(120)); // Creation + limit has passed, but last answer + limit has not.
        assertThat(decide(game, NOW.plusSeconds(1000))).isEqualTo(new Decision(Action.INACTIVITY, NOW.plusSeconds(130)));
        assertThat(game.getScore()).isEqualTo(100L); // No inactivity payout/state is applied by the policy.
    }

    @Test void backwardClockBeforeLatestAnswerCannotBeUsedToExtendWaitingPeriod() {
        var game = between(false, 86400); var before = state(game);
        error(() -> timing.decide(game, NOW.plusSeconds(10).minusNanos(1)));
        assertThat(state(game)).isEqualTo(before);
    }

    private GameSession incomplete(GameSessionPhase phase) {
        var game = mock(GameSession.class);
        when(game.getPhase()).thenReturn(phase);
        when(game.getActivePlayerId()).thenReturn(new UUID(0, 4));
        when(game.getCreatedAt()).thenReturn(NOW);
        return game;
    }

    @Test void missingTimedDeadlineFailsRatherThanGuessingAnExpiry() {
        var game = incomplete(GameSessionPhase.QUESTION_ACTIVE);
        when(game.isTimerEnabled()).thenReturn(true);
        error(() -> timing.decide(game, NOW.plusSeconds(100)));
    }

    @Test void missingSavedInactivityRuleCannotGuessTheDefault() {
        var game = incomplete(GameSessionPhase.BETWEEN_QUESTIONS);
        when(game.getLastAnsweredAt()).thenReturn(NOW);
        error(() -> timing.decide(game, NOW.plusSeconds(100000)));
    }

    @Test void missingSavedGameCannotProduceAnEvent() {
        error(() -> timing.decide(null, NOW));
    }

    @Test void missingCreationTimeCannotEstablishSafeServerTime() {
        var game = incomplete(GameSessionPhase.CREATED);
        when(game.getCreatedAt()).thenReturn(null);
        error(() -> timing.decide(game, NOW));
    }

    private void error(Runnable action) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
}

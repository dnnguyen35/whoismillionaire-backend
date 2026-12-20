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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Pure payout/state eligibility tests, no context or persistence. */
class GameAbandonmentServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:30:00.123456Z"), ZoneOffset.UTC);
    private static final Instant NOW = CLOCK.instant();
    private final GameAbandonmentService abandonment = new GameAbandonmentService(new GameTimingService());

    private GameSession created(boolean timed) {
        var definition = new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(900L, false)), 10, 120, true, true, true);
        new GameRuleValidationService().validate(definition);
        return new GameSession(new Player("Abandon fixture", AvatarCode.AVATAR_01, NOW),
                new GameRuleSet(definition, NOW), timed, new UUID(0, 1),
                List.of(candidate(1), candidate(2), candidate(3)), NOW);
    }

    private QuestionSelectionCandidate candidate(int number) {
        return new QuestionSelectionCandidate(number, new UUID(0, number + 1), 1, number, 1, "abandon_" + number);
    }

    private GameSession between(boolean timed) {
        var game = created(timed);
        game.present(1, NOW.plusSeconds(1), NOW.plusSeconds(11));
        game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(32) : null);
        game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5)));
        game.present(2, NOW.plusSeconds(6), NOW.plusSeconds(16));
        game.startAnswering(NOW.plusSeconds(7), timed ? NOW.plusSeconds(37) : null);
        game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 300, 100, false, NOW.plusSeconds(10)));
        return game;
    }

    private List<Object> state(GameSession game) {
        return Arrays.asList(game.getId(), game.getPhase(), game.getActivePlayerId(), game.getCurrentQuestionNumber(),
                game.getCreatedAt(), game.isTimerEnabled(), game.getRuleSet().getId(), game.getPresentedAt(),
                game.getPresentationExpiresAt(), game.getAnswerStartedAt(), game.getExpiresAt(), game.getScore(),
                game.getGuaranteedScore(), game.getLastAnsweredAt(), game.getInactivityExpiresAt(),
                game.getResult(), game.getFinishedAt(), game.getRevision(), game.getQuestions());
    }

    private GameAbandonmentService.Result calculate(GameSession game, Instant now) {
        var before = state(game);
        try { return abandonment.calculate(game, now); }
        finally { assertThat(state(game)).isEqualTo(before); }
    }

    @ParameterizedTest
    @CsvSource({"CREATED,true", "CREATED,false", "PRESENTING,true", "PRESENTING,false",
            "QUESTION_ACTIVE,true", "QUESTION_ACTIVE,false", "BETWEEN_QUESTIONS,true", "BETWEEN_QUESTIONS,false"})
    void everyUnfinishedPhaseInBothModesPaysOnlyEarnedGuarantee(GameSessionPhase phase, boolean timed) {
        var game = phase == GameSessionPhase.BETWEEN_QUESTIONS ? between(timed) : created(timed);
        if (phase == GameSessionPhase.PRESENTING || phase == GameSessionPhase.QUESTION_ACTIVE) {
            game.present(1, NOW.plusSeconds(1), NOW.plusSeconds(11));
        }
        if (phase == GameSessionPhase.QUESTION_ACTIVE) {
            game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(32) : null);
        }
        var at = NOW.plusSeconds(10).plusNanos(789);
        long guarantee = phase == GameSessionPhase.BETWEEN_QUESTIONS ? 100 : 0;
        assertThat(calculate(game, at)).isEqualTo(
                new GameAbandonmentService.Result(guarantee, guarantee, at.truncatedTo(ChronoUnit.MICROS)));
        assertThat(game.getResult()).isNull();
        assertThat(game.getFinishedAt()).isNull();
        if (phase != GameSessionPhase.BETWEEN_QUESTIONS) assertThat(game.getLastAnsweredAt()).isNull();
        if (phase == GameSessionPhase.CREATED) assertThat(game.getCurrentQuestionNumber()).isNull();
    }

    @Test void laterUntimedQuestionRetainsPriorGuaranteeAfterLongWaitWithoutInventingADeadline() {
        var game = between(false);
        game.present(3, NOW.plusSeconds(11), NOW.plusSeconds(21));
        game.startAnswering(NOW.plusSeconds(12), null);
        var at = NOW.plusSeconds(172800);
        assertThat(calculate(game, at)).isEqualTo(new GameAbandonmentService.Result(100, 100, at));
        assertThat(game.getExpiresAt()).isNull();
        assertThat(game.getLastAnsweredAt()).isEqualTo(NOW.plusSeconds(10));
    }

    @ParameterizedTest @CsvSource({"PRESENTING", "QUESTION_ACTIVE", "BETWEEN_QUESTIONS"})
    void exactDueLifecycleMustBeReconciledBeforeAnExit(GameSessionPhase phase) {
        var game = between(true);
        Instant deadline;
        if (phase == GameSessionPhase.BETWEEN_QUESTIONS) deadline = game.getInactivityExpiresAt();
        else {
            game.present(3, NOW.plusSeconds(11), NOW.plusSeconds(21));
            deadline = game.getPresentationExpiresAt();
            if (phase == GameSessionPhase.QUESTION_ACTIVE) {
                game.startAnswering(NOW.plusSeconds(12), NOW.plusSeconds(42));
                deadline = game.getExpiresAt();
            }
        }
        assertThat(calculate(game, deadline.minusNanos(1)).score()).isEqualTo(100);
        error(game, deadline, ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void untimedPresentationStillRequiresDueActivationBeforeAbandonment() {
        var game = created(false);
        game.present(1, NOW, NOW.plusSeconds(10));
        error(game, NOW.plusSeconds(10), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        game.startAnswering(NOW.plusSeconds(10), null);
        assertThat(calculate(game, NOW.plusSeconds(10)).score()).isZero();
    }

    @Test void finishedResultCannotBeReplaced() {
        var game = between(true);
        game.finishInactivity(game.getInactivityExpiresAt());
        error(game, NOW.plusSeconds(131), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void releasedUnfinishedRootCannotBePaidAgain() {
        var game = created(false);
        ReflectionTestUtils.setField(game, "activePlayerId", null);
        error(game, NOW, ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void backwardServerClockCannotChooseAnEarlierExitTime() {
        error(between(true), NOW.plusSeconds(10).minusNanos(1), ErrorCode.INTERNAL_ERROR);
    }

    @Test void inconsistentStoredIdleDeadlineCannotExtendEligibility() {
        var game = between(false);
        ReflectionTestUtils.setField(game, "inactivityExpiresAt", NOW.plusSeconds(131));
        error(game, NOW.plusSeconds(20), ErrorCode.INTERNAL_ERROR);
    }

    @Test void missingSavedGameOrServerTimeCannotProduceAPayout() {
        assertThat(catchThrowableOfType(AppException.class, () -> abandonment.calculate(null, NOW)).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(catchThrowableOfType(AppException.class, () -> abandonment.calculate(created(false), null)).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    private void error(GameSession game, Instant now, ErrorCode code) {
        assertThat(catchThrowableOfType(AppException.class, () -> calculate(game, now)).getErrorCode()).isEqualTo(code);
    }
}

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
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Pure payout/state eligibility tests, no context or persistence. */
class GameStoppingServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:30:00.123456Z"), ZoneOffset.UTC);
    private static final Instant NOW = CLOCK.instant();
    private final GameStoppingService stopping = new GameStoppingService(new GameTimingService());

    private GameSession created(boolean timed) {
        var definition = new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(900L, false)), 10, 120, true, true, true);
        new GameRuleValidationService().validate(definition);
        return new GameSession(new Player("Stop fixture", AvatarCode.AVATAR_01, NOW),
                new GameRuleSet(definition, NOW), timed, new UUID(0, 1),
                List.of(candidate(1), candidate(2), candidate(3)), NOW);
    }

    private QuestionSelectionCandidate candidate(int number) {
        return new QuestionSelectionCandidate(number, new UUID(0, number + 1), 1, number, 1, "stop_" + number);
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

    private GameStoppingService.Result calculate(GameSession game, Instant now) {
        var before = state(game);
        try { return stopping.calculate(game, now); }
        finally { assertThat(state(game)).isEqualTo(before); }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void stopKeepsReachedTotalAndGuaranteeWithoutRescoringOrUsingOldAnswerExpiry(boolean timed) {
        var game = between(timed);
        var at = NOW.plusSeconds(100).plusNanos(789);
        assertThat(calculate(game, at)).isEqualTo(new GameStoppingService.Result(300, 100, at.truncatedTo(ChronoUnit.MICROS)));
        assertThat(game.getResult()).isNull(); assertThat(game.getFinishedAt()).isNull();
        assertThat(game.getActivePlayerId()).isEqualTo(game.getPlayer().getId());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void stopIsAllowedJustBeforeIdleExpiryButCannotBypassExactExpiry(boolean due) {
        var game = between(false); var end = NOW.plusSeconds(130);
        if (due) error(game, end, ErrorCode.GAME_SESSION_STATE_CONFLICT);
        else assertThat(calculate(game, end.minusNanos(1)))
                .isEqualTo(new GameStoppingService.Result(300, 100, end.minusNanos(1000)));
    }

    @Test void activeStopKeepsEarnedScoreUntilTheExactAnswerDeadline() {
        var game = between(true);
        var deadline = NOW.plusSeconds(42);
        game.present(3, NOW.plusSeconds(11), NOW.plusSeconds(21));
        game.startAnswering(NOW.plusSeconds(12), deadline);
        var before = deadline.minusNanos(1000);
        assertThat(calculate(game, before)).isEqualTo(new GameStoppingService.Result(300, 100, before));
        error(game, deadline, ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @ParameterizedTest
    @EnumSource(value = GameSessionPhase.class, names = {"BETWEEN_QUESTIONS", "QUESTION_ACTIVE"}, mode = EnumSource.Mode.EXCLUDE)
    void otherPhasesCannotStopOrChangeAnExistingResult(GameSessionPhase phase) {
        var game = created(true);
        if (phase != GameSessionPhase.CREATED) game.present(1, NOW, NOW.plusSeconds(10));
        if (phase == GameSessionPhase.FINISHED) {
            game.startAnswering(NOW.plusSeconds(1), NOW.plusSeconds(31));
            game.applyAnswer(new GameAnswer(game, "B", "A", GameAnswerOutcome.WRONG, 0, 0, false, NOW.plusSeconds(2)));
        }
        assertThat(game.getPhase()).isEqualTo(phase);
        error(game, NOW.plusSeconds(3), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void releasedRootCannotBePaidAgain() {
        var game = between(true); ReflectionTestUtils.setField(game, "activePlayerId", null);
        error(game, NOW.plusSeconds(20), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void backwardServerClockBeforeLastAnswerCannotChooseAnEarlierStopTime() {
        error(between(true), NOW.plusSeconds(10).minusNanos(1), ErrorCode.INTERNAL_ERROR);
    }

    @Test void inconsistentStoredIdleDeadlineCannotBeUsedToExtendStopEligibility() {
        var game = between(false);
        ReflectionTestUtils.setField(game, "inactivityExpiresAt", NOW.plusSeconds(131));
        error(game, NOW.plusSeconds(20), ErrorCode.INTERNAL_ERROR);
    }

    @Test void missingSavedGameOrServerTimeCannotProduceAPayout() {
        assertThat(catchThrowableOfType(AppException.class, () -> stopping.calculate(null, NOW)).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(catchThrowableOfType(AppException.class, () -> stopping.calculate(between(false), null)).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    private void error(GameSession game, Instant now, ErrorCode code) {
        assertThat(catchThrowableOfType(AppException.class, () -> calculate(game, now)).getErrorCode()).isEqualTo(code);
    }
}

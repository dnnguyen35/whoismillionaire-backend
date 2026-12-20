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
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GameReconciliationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T04:00:00.123456Z");
    private final LoginIdentityRepository players = mock(LoginIdentityRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameAnswerRepository answers = mock(GameAnswerRepository.class);
    private final Clock clock = mock(Clock.class);
    private final GameReconciliationService service = new GameReconciliationService(players, games, answers,
            new GameTimingService(), new GameScoringService(), clock);

    private GameSession game(boolean timed) {
        var rules = new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(500L, true)), 10, 120, true, true, true);
        var game = new GameSession(new Player("Fixture", AvatarCode.AVATAR_01, NOW), new GameRuleSet(rules, NOW),
                timed, UUID.randomUUID(), List.of(candidate(1), candidate(2), candidate(3)), NOW);
        when(players.lockCurrentPlayer(game.getPlayer().getId())).thenReturn(Optional.of(game.getPlayer()));
        when(games.lockCurrentByIdAndPlayerId(game.getId(), game.getPlayer().getId())).thenReturn(Optional.of(game));
        when(clock.instant()).thenReturn(NOW.plusSeconds(1000));
        return game;
    }

    private QuestionSelectionCandidate candidate(int n) {
        return new QuestionSelectionCandidate(n, new UUID(0, n), 1, 1, 1, "concept_" + n);
    }

    private void present(GameSession game) {
        game.present(1, NOW, NOW.plusSeconds(10));
        when(games.findQuestionByNumberAndPlayerId(game.getId(), game.getPlayer().getId(), 1))
                .thenReturn(Optional.of(new GameCurrentQuestion(1, new UUID(0, 1), 1, 1, "Question", "A", "B", "C", "D")));
    }

    private void answerKey(GameSession game) {
        when(games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), game.getPlayer().getId()))
                .thenReturn(Optional.of(new GameAnswerKey(game.getCurrentQuestionNumber(), new UUID(0, 1), "A", "Explanation")));
    }

    private void reconcile(GameSession game) { service.reconcile(game.getPlayer().getId(), game.getId()); }

    @Test void createdRunIsUnchangedAndClockIsSampledAfterBothLocks() {
        var game = game(true); reconcile(game);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.CREATED);
        assertThat(game.getActivePlayerId()).isEqualTo(game.getPlayer().getId());
        var order = inOrder(players, games, clock);
        order.verify(players).lockCurrentPlayer(game.getPlayer().getId());
        order.verify(games).lockCurrentByIdAndPlayerId(game.getId(), game.getPlayer().getId());
        order.verify(clock).instant();
        verify(answers, never()).insert(any());
    }

    @Test void presentationBeforeItsDeadlineIsUnchanged() {
        var game = game(true); present(game); when(clock.instant()).thenReturn(NOW.plusSeconds(10).minusNanos(1000));
        reconcile(game);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(game.getAnswerStartedAt()).isNull();
        verify(answers, never()).insert(any());
    }

    @Test void exactPresentationEndActivatesUsingSavedTierWithoutPrematureTimeout() {
        var game = game(true); present(game); when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        reconcile(game);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(40));
        verify(answers, never()).insert(any());
    }

    @Test void latePresentationActivatesThenTimesOutAtOriginalDeadlineWithProcessingTimeId() {
        var game = game(true); present(game); answerKey(game); reconcile(game);
        var captured = ArgumentCaptor.forClass(GameAnswer.class); verify(answers).insert(captured.capture());
        var answer = captured.getValue();
        assertThat(answer.getOutcome()).isEqualTo(GameAnswerOutcome.TIMEOUT);
        assertThat(answer.getSelectedOption()).isNull(); assertThat(answer.getCorrectOption()).isEqualTo("A");
        assertThat(answer.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(answer.getAnsweredAt()).isEqualTo(NOW.plusSeconds(40));
        assertThat(answer.getRecordedAt()).isEqualTo(NOW.plusSeconds(1000));
        assertThat(answer.getId().version()).isEqualTo(7);
        assertThat(answer.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.plusSeconds(1000).toEpochMilli());
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(game.getResult()).isEqualTo(GameSessionResult.LOST); assertThat(game.getScore()).isZero();
        assertThat(game.getFinishedAt()).isEqualTo(NOW.plusSeconds(40)); assertThat(game.getActivePlayerId()).isNull();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void activeTimedQuestionFinalizesOnlyAtExactExpiry(boolean due) {
        var game = game(true); present(game); game.startAnswering(NOW, NOW.plusSeconds(30)); answerKey(game);
        when(clock.instant()).thenReturn(due ? NOW.plusSeconds(30) : NOW.plusSeconds(30).minusNanos(1000));
        reconcile(game);
        assertThat(game.getPhase()).isEqualTo(due ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getFinishedAt()).isEqualTo(due ? NOW.plusSeconds(30) : null);
    }

    @Test void lateUntimedPresentationAndRepeatedLongWaitNeverCreateDeadlineOrAnswer() {
        var game = game(false); present(game); when(clock.instant()).thenReturn(NOW.plusSeconds(300000));
        reconcile(game); reconcile(game);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(game.getExpiresAt()).isNull(); assertThat(game.getInactivityExpiresAt()).isNull();
        verify(answers, never()).insert(any());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void inactivityPreservesLastAnswerAndPaysEarnedGuaranteeIncludingLastMilestone(boolean atMilestone) {
        var game = game(false); present(game); game.startAnswering(NOW, null);
        game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(1)));
        if (!atMilestone) {
            game.present(2, NOW.plusSeconds(2), NOW.plusSeconds(12)); game.startAnswering(NOW.plusSeconds(2), null);
            game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 300, 100, false, NOW.plusSeconds(3)));
        }
        var lastAnswer = game.getLastAnsweredAt(); var end = game.getInactivityExpiresAt();
        when(clock.instant()).thenReturn(end.minusNanos(1000)); reconcile(game);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        when(clock.instant()).thenReturn(end); reconcile(game); reconcile(game);
        assertThat(game.getResult()).isEqualTo(GameSessionResult.INACTIVITY);
        assertThat(game.getScore()).isEqualTo(100); assertThat(game.getGuaranteedScore()).isEqualTo(100);
        assertThat(game.getLastAnsweredAt()).isEqualTo(lastAnswer); assertThat(game.getFinishedAt()).isEqualTo(end);
        assertThat(game.getActivePlayerId()).isNull(); verify(answers, never()).insert(any());
    }

    @Test void backwardClockRejectsBeforeMutation() {
        var game = game(true); present(game); when(clock.instant()).thenReturn(NOW.minusSeconds(1));
        error(() -> reconcile(game), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
        verify(answers, never()).insert(any());
    }

    @Test void missingFrozenQuestionRejectsBeforeActivation() {
        var game = game(true); game.present(1, NOW, NOW.plusSeconds(10));
        error(() -> reconcile(game), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
    }

    @Test void missingSavedTierRejectsBeforeActivation() {
        var game = game(true); present(game);
        when(games.findQuestionByNumberAndPlayerId(game.getId(), game.getPlayer().getId(), 1))
                .thenReturn(Optional.of(new GameCurrentQuestion(1, new UUID(0, 1), 4, 1, "Question", "A", "B", "C", "D")));
        error(() -> reconcile(game), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
    }

    @Test void missingFrozenAnswerKeyRejectsBeforeFinalization() {
        var game = game(true); present(game); game.startAnswering(NOW, NOW.plusSeconds(30));
        error(() -> reconcile(game), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        verify(answers, never()).insert(any());
    }

    @Test void inconsistentSavedInactivityDeadlineCannotPayOrReleaseRun() {
        var game = game(false); present(game); game.startAnswering(NOW, null);
        game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(1)));
        ReflectionTestUtils.setField(game, "inactivityExpiresAt", NOW.plusSeconds(122));
        error(() -> reconcile(game), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(game.getActivePlayerId()).isEqualTo(game.getPlayer().getId());
    }

    @Test void invalidIdentifiersAreRejected() {
        error(() -> service.reconcile(null, UUID.randomUUID()), ErrorCode.INVALID_REQUEST);
    }

    @Test void missingPlayerIsRejectedBeforeSessionLockOrClockRead() {
        error(() -> service.reconcile(UUID.randomUUID(), UUID.randomUUID()), ErrorCode.GAME_SESSION_NOT_FOUND);
        verify(clock, never()).instant();
    }

    @Test void foreignOrMissingOwnedSessionIsRejectedBeforeClockRead() {
        var game = game(true);
        when(games.lockCurrentByIdAndPlayerId(game.getId(), game.getPlayer().getId())).thenReturn(Optional.empty());
        error(() -> reconcile(game), ErrorCode.GAME_SESSION_NOT_FOUND);
        verify(clock, never()).instant();
    }

    private void error(Runnable action, ErrorCode code) {
        assertThat(catchThrowableOfType(AppException.class, action::run).getErrorCode()).isEqualTo(code);
    }
}

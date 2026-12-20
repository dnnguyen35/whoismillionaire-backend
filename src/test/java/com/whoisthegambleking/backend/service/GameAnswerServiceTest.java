package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GameAnswerServiceTest {
    private final PhoneFriendService phoneService = mock(PhoneFriendService.class);
    private final ExpertPanelService expertService = mock(ExpertPanelService.class);
    private final AudienceService audienceService = mock(AudienceService.class);
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameAudienceUseRepository audiences = mock(GameAudienceUseRepository.class);
    private final GamePresentationCommandRepository commands = mock(GamePresentationCommandRepository.class);
    private final GameAnswerRepository answers = mock(GameAnswerRepository.class);
    private final GameFiftyFiftyUseRepository fiftyFiftyUses = mock(GameFiftyFiftyUseRepository.class);
    private final Player player = new Player("Guest", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(3600));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final UUID request = new UUID(0, 1);
    private GameSession game;

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        setup(true);
    }

    private void setup(boolean timed) {
        var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 37),
                new GameRuleRequest.Tier(0, 47), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(900L, false)), 12, 86400, true, true, true), NOW);
        game = new GameSession(player, rules, timed, new UUID(0, 3),
                List.of(new QuestionSelectionCandidate(1, new UUID(0, 11), 1, 1, 1, "first"),
                        new QuestionSelectionCandidate(2, new UUID(0, 12), 1, 2, 1, "second"),
                        new QuestionSelectionCandidate(3, new UUID(0, 13), 1, 3, 1, "third")), NOW);
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
        for (int number = 1; number <= 3; number++) {
            var version = new UUID(0, 10 + number);
            when(games.findAnswerKeyByNumberAndPlayerId(game.getId(), player.getId(), number))
                    .thenReturn(Optional.of(new GameAnswerKey(number, version, "B", "Saved explanation " + number)));
            when(games.findQuestionByNumberAndPlayerId(game.getId(), player.getId(), number))
                    .thenReturn(Optional.of(new GameCurrentQuestion(number, version, 1, number, "Saved question", "A", "B", "C", "D")));
        }
        game.present(1, NOW, NOW.plusSeconds(12));
        game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(39) : null);
    }

    private GameAnswerService service(Instant now) {
        return service(Clock.fixed(now, ZoneOffset.UTC));
    }

    private GameAnswerService service(Clock clock) {
        return new GameAnswerService(identities, families, credentials, games, commands, answers, fiftyFiftyUses, audiences,
                new GameScoringService(), Mappers.getMapper(GameAnswerMapper.class), reconciliation(), clock);
    }

    private GamePresentationService presentation(Instant now) {
        return new GamePresentationService(identities, families, credentials, games, commands, fiftyFiftyUses, audienceService, phoneService, expertService,
                Mappers.getMapper(GamePresentationMapper.class), reconciliation(), Clock.fixed(now, ZoneOffset.UTC));
    }

    private GameReconciliationService reconciliation() {
        return new GameReconciliationService(mock(LoginIdentityRepository.class), games, answers,
                new GameTimingService(), new GameScoringService(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void error(Runnable action, ErrorCode expected) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(expected);
        verify(commands, never()).insert(any());
        verify(answers, never()).insert(any());
    }

    @Test void resultReloadReturnsOriginalAnswerWhileReconcilingCurrentPresentation() {
        var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5));
        game.applyAnswer(answer); game.present(2, NOW.plusSeconds(6), NOW.plusSeconds(18));
        when(answers.findBySessionIdAndQuestionNumberAndPlayerId(game.getId(), 1, player.getId())).thenReturn(Optional.of(answer));
        var result = service(NOW.plusSeconds(20)).result(principal, game.getId(), 1);
        assertThat(result.correctOption()).isEqualTo("B");
        assertThat(result.explanation()).isEqualTo("Saved explanation 1");
        assertThat(result.phase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(result.answeredAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getPresentationExpiresAt()).isEqualTo(NOW.plusSeconds(18));
        assertThat(game.getScore()).isEqualTo(100);
        verifyNoInteractions(commands); verify(answers, never()).insert(any());
    }

    @Test void unansweredResultIsHiddenBeforeAnyFrozenAnswerLookup() {
        error(() -> service(NOW.plusSeconds(5)).result(principal, game.getId(), 2), ErrorCode.GAME_ANSWER_NOT_FOUND);
        verify(games, never()).findAnswerKeyByNumberAndPlayerId(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        verifyNoInteractions(commands);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
    }

    @Test void malformedResultInputNeverLocksIdentity() {
        error(() -> service(NOW).result(principal, null, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).result(principal, game.getId(), 101), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, answers, commands, games);
    }

    @Test void foreignResultCannotReadAnswersOrExplanation() {
        error(() -> service(NOW).result(principal, new UUID(0, 99), 1), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(answers, commands);
    }

    @Test void revokedFamilyCannotReloadAResult() {
        family.revoke(NOW);
        error(() -> service(NOW).result(principal, game.getId(), 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, answers, commands);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void correctAnswerUsesFrozenOptionSavedTotalAndServerTimeInBothModes(boolean timed) {
        setup(timed);
        var at = NOW.plusNanos(5123456789L);
        var result = service(at).submit(principal, game.getId(), request, 1, "B");
        assertThat(result.score()).isEqualTo(100);
        assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.phase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(result.won()).isFalse();
        assertThat(result.outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
        assertThat(result.correctOption()).isEqualTo("B");
        assertThat(result.explanation()).isEqualTo("Saved explanation 1");
        assertThat(result.answeredAt()).isEqualTo(NOW.plusNanos(5123456000L));
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(39) : null);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(game.getScore()).isEqualTo(result.score());
        assertThat(game.getLastAnsweredAt()).isEqualTo(result.answeredAt());
        assertThat(game.getActivePlayerId()).isEqualTo(player.getId());
        var capture = ArgumentCaptor.forClass(GameAnswer.class); verify(answers).insert(capture.capture());
        assertThat(capture.getValue().getId().version()).isEqualTo(7);
        var receipt = ArgumentCaptor.forClass(GamePresentationCommand.class); verify(commands).insert(receipt.capture());
        assertThat(receipt.getValue().getAnswerId()).isEqualTo(capture.getValue().getId());
        assertThat(receipt.getValue().getSelectedOption()).isEqualTo("B");
    }

    private void reachQuestion(int number, boolean timed) {
        for (int current = 1; current < number; current++) {
            var prior = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT,
                    current == 1 ? 100 : 300, 100, false, NOW.plusSeconds(current * 10L));
            game.applyAnswer(prior);
            var at = NOW.plusSeconds(current * 10L + 1);
            game.present(current + 1, at, at.plusSeconds(12));
            game.startAnswering(at, timed ? at.plusSeconds(37) : null);
        }
    }

    @Test void wrongAnswerFallsToReachedGuaranteeAndReleasesRunWithoutWin() {
        reachQuestion(2, true);
        var result = service(NOW.plusSeconds(15)).submit(principal, game.getId(), request, 2, "A");
        assertThat(result.score()).isEqualTo(100);
        assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
        assertThat(result.won()).isFalse();
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(game.getResult()).isEqualTo(GameSessionResult.LOST);
        assertThat(game.getFinishedAt()).isEqualTo(NOW.plusSeconds(15));
        assertThat(game.getActivePlayerId()).isNull();
    }

    private GameFiftyFiftyUse fiftyFifty() {
        var use = new GameFiftyFiftyUse(game, new UUID(0, 11), List.of("A", "D"), NOW.plusSeconds(3));
        when(fiftyFiftyUses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        return use;
    }

    @ParameterizedTest @ValueSource(strings = {"A", "D"})
    void eitherEliminatedOptionRejectsWithoutFinalizingOrScoring(String option) {
        fiftyFifty();
        error(() -> service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 1, option),
                ErrorCode.GAME_OPTION_ELIMINATED);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getScore()).isZero();
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(39));
    }

    @ParameterizedTest @ValueSource(strings = {"B", "C"})
    void eitherRemainingOptionIsEvaluatedNormally(String option) {
        fiftyFifty();
        var result = service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 1, option);
        assertThat(result.outcome()).isEqualTo(option.equals("B") ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG);
        assertThat(game.getScore()).isEqualTo(result.score());
        assertThat(game.getPhase()).isEqualTo(result.phase());
    }

    @Test void eliminationsOnEarlierQuestionDoNotRejectSameLabelOnNextQuestion() {
        fiftyFifty(); reachQuestion(2, true);
        var result = service(NOW.plusSeconds(15)).submit(principal, game.getId(), request, 2, "A");
        assertThat(result.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
        assertThat(result.questionNumber()).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(strings = {"version", "timing", "clock"})
    void inconsistentSavedEliminationOrBackwardClockCannotFinalize(String changed) {
        var use = fiftyFifty();
        if (changed.equals("version")) ReflectionTestUtils.setField(use, "questionVersionId", new UUID(0, 12));
        if (changed.equals("timing")) ReflectionTestUtils.setField(use, "timerEnabled", false);
        error(() -> service(NOW.plusSeconds(changed.equals("clock") ? 2 : 5))
                .submit(principal, game.getId(), request, 1, "B"), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getScore()).isZero();
    }

    @Test void finalCorrectUsesConfiguredCountAndTotalRatherThanAddingEarlierScores() {
        setup(false); reachQuestion(3, false);
        var result = service(NOW.plusSeconds(25)).submit(principal, game.getId(), request, 3, "B");
        assertThat(result.score()).isEqualTo(900);
        assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.won()).isTrue();
        assertThat(game.getResult()).isEqualTo(GameSessionResult.WON);
        assertThat(game.getActivePlayerId()).isNull();
        assertThat(game.getExpiresAt()).isNull();
    }

    @Test void answerOneMicrosecondBeforeDeadlineIsAccepted() {
        var result = service(NOW.plusSeconds(39).minusNanos(1000)).submit(principal, game.getId(), request, 1, "B");
        assertThat(result.outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
    }

    @Test void answerAtExactDeadlineIsRejectedWithoutWritingOrScoring() {
        error(() -> service(NOW.plusSeconds(39)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.GAME_ANSWER_EXPIRED);
        assertThat(game.getScore()).isZero();
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
    }

    @Test void untimedAnswerAfterMoreThanInactivityLimitHasNoDeadline() {
        setup(false);
        // Keep auth eligible; inactivity applies between questions, not to this question's answer.
        var longFamily = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(300000));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(longFamily));
        var result = service(NOW.plusSeconds(172800)).submit(principal, game.getId(), request, 1, "B");
        assertThat(result.expiresAt()).isNull();
        assertThat(result.answeredAt()).isEqualTo(NOW.plusSeconds(172800));
        assertThat(result.score()).isEqualTo(100);
    }

    private void presenting(boolean timed) {
        setup(timed);
        ReflectionTestUtils.setField(game, "phase", GameSessionPhase.PRESENTING);
        ReflectionTestUtils.setField(game, "answerStartedAt", null);
        ReflectionTestUtils.setField(game, "expiresAt", null);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void presentationExpiryActivatesUsingSavedEndBeforeEvaluatingAnswer(boolean timed) {
        presenting(timed);
        var result = service(NOW.plusSeconds(12)).submit(principal, game.getId(), request, 1, "B");
        assertThat(result.answerStartedAt()).isEqualTo(NOW.plusSeconds(12));
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(49) : null);
    }

    @Test void presentingBeforeExplicitStartCannotAcceptAnswer() {
        presenting(true);
        error(() -> service(NOW.plusSeconds(3)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(game.getAnswerStartedAt()).isNull();
    }

    @Test void replayAfterNextPresentationReturnsOriginalAnswerAndDoesNotResetTiming() {
        var first = service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 1, "B");
        var capture = ArgumentCaptor.forClass(GameAnswer.class); verify(answers).insert(capture.capture());
        var receipt = new GamePresentationCommand(game, request, capture.getValue());
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        when(answers.findBySessionIdAndQuestionNumberAndPlayerId(game.getId(), 1, player.getId())).thenReturn(Optional.of(capture.getValue()));
        game.present(2, NOW.plusSeconds(6), NOW.plusSeconds(18));
        clearInvocations(answers, commands, fiftyFiftyUses, audiences);
        var replay = service(NOW.plusSeconds(200)).submit(principal, game.getId(), request, 1, "B");
        assertThat(replay).isEqualTo(first);
        assertThat(game.getCurrentQuestionNumber()).isEqualTo(2);
        assertThat(game.getPresentedAt()).isEqualTo(NOW.plusSeconds(6));
        verify(answers, never()).insert(any()); verify(commands, never()).insert(any());
        verifyNoInteractions(fiftyFiftyUses, audiences);
    }

    @ParameterizedTest @ValueSource(strings = {"option", "question", "action"})
    void changedPayloadOrActionUnderSameRequestConflicts(String changed) {
        var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5));
        var receipt = changed.equals("action")
                ? new GamePresentationCommand(game, request, GamePresentationAction.START_ANSWERING, NOW.plusSeconds(2))
                : new GamePresentationCommand(game, request, answer);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        error(() -> service(NOW.plusSeconds(6)).submit(principal, game.getId(), request,
                changed.equals("question") ? 2 : 1, changed.equals("option") ? "A" : "B"), ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(game.getScore()).isZero();
        verifyNoInteractions(answers);
    }

    @Test void newRequestForAlreadyFinalizedQuestionCannotChangeAnswer() {
        var prior = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5));
        game.applyAnswer(prior);
        error(() -> service(NOW.plusSeconds(6)).submit(principal, game.getId(), request, 1, "A"), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(game.getScore()).isEqualTo(100);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void missingOrMismatchedStoredAnswerCannotBeReplayed(boolean mismatched) {
        var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5));
        var receipt = new GamePresentationCommand(game, request, answer);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        if (mismatched) {
            var other = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(6));
            when(answers.findBySessionIdAndQuestionNumberAndPlayerId(game.getId(), 1, player.getId())).thenReturn(Optional.of(other));
        }
        error(() -> service(NOW.plusSeconds(7)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getScore()).isZero();
    }

    @Test void inconsistentAlreadyPersistedAnswerCannotBeFinalizedAgain() {
        var prior = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5));
        when(answers.findBySessionIdAndQuestionNumberAndPlayerId(game.getId(), 1, player.getId())).thenReturn(Optional.of(prior));
        error(() -> service(NOW.plusSeconds(6)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void wrongCurrentQuestionDoesNotReadItsAnswerKey() {
        error(() -> service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 2, "B"), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        verify(games, never()).findAnswerKeyByNumberAndPlayerId(any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test void missingFrozenKeyFailsWithoutRecordingAnything() {
        when(games.findAnswerKeyByNumberAndPlayerId(game.getId(), player.getId(), 1)).thenReturn(Optional.empty());
        error(() -> service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getScore()).isZero();
    }

    @Test void revokedFamilyDeniesBeforeReplayOrGameLookup() {
        family.revoke(NOW);
        error(() -> service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, answers, games);
    }

    @Test void missingOwnedFamilyDeniesBeforeLockingForeignFamily() {
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service(NOW).submit(principal, game.getId(), request, 1, "B"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(credentials, commands, answers, games);
    }

    @Test void missingFreshFamilyDeniesBeforeReplay() {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service(NOW).submit(principal, game.getId(), request, 1, "B"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, answers, games);
    }

    @Test void wrongFamilyKindDeniesBeforeReplay() {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(
                new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600))));
        error(() -> service(NOW).submit(principal, game.getId(), request, 1, "B"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, answers, games);
    }

    @Test void familyExpiryWhileWaitingForGameIsRecheckedBeforeReplay() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).submit(principal, game.getId(), request, 1, "B"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, answers);
    }

    @Test void lockedCurrentAccountCannotReplayOrReadGame() {
        var account = new Account("fixture@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
        ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED); player.linkAccount(account, NOW);
        error(() -> service(NOW).submit(principal, game.getId(), request, 1, "B"), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, commands, answers, games);
    }

    @Test void foreignOrMissingGameDeniesBeforeReceiptLookup() {
        error(() -> service(NOW).submit(principal, new UUID(0, 99), request, 1, "B"), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(commands, answers);
    }

    @Test void backwardServerClockCannotAnswerBeforeSavedActivation() {
        error(() -> service(NOW.plusSeconds(1)).submit(principal, game.getId(), request, 1, "B"), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getScore()).isZero();
    }

    @Test void malformedInputNeverLocksIdentity() {
        error(() -> service(NOW).submit(principal, null, request, 1, "B"), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).submit(principal, game.getId(), null, 1, "B"), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).submit(principal, game.getId(), request, 101, "B"), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).submit(principal, game.getId(), request, 1, "b"), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).submit(principal, game.getId(), request, 1, null), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, games, commands, answers);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void nextOpenKeepsEarnedScoresAndStartsFreshPresentationWithoutAnAnswerDeadline(boolean timed) {
        setup(timed);
        game.applyAnswer(new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5)));
        var result = presentation(NOW.plusSeconds(8)).open(principal, game.getId(), request, 2);
        assertThat(result.phase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(result.questionNumber()).isEqualTo(2);
        assertThat(result.presentedAt()).isEqualTo(NOW.plusSeconds(8));
        assertThat(result.answerStartedAt()).isNull(); assertThat(result.expiresAt()).isNull();
        assertThat(game.getScore()).isEqualTo(100); assertThat(game.getGuaranteedScore()).isEqualTo(100);
        assertThat(game.isTimerEnabled()).isEqualTo(timed);
    }

    @Test void betweenQuestionsRejectsStartOrReopeningOldOrSkippingQuestionAndBackwardClock() {
        game.applyAnswer(new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(5)));
        error(() -> presentation(NOW.plusSeconds(6)).startAnswering(principal, game.getId(), request, 2), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        error(() -> presentation(NOW.plusSeconds(6)).open(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        error(() -> presentation(NOW.plusSeconds(6)).open(principal, game.getId(), request, 3), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        error(() -> presentation(NOW.plusSeconds(4)).open(principal, game.getId(), request, 2), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getLastAnsweredAt()).isEqualTo(NOW.plusSeconds(5));
    }
    private GameAudienceUse audience() {
        var use = new GameAudienceUse(game, new UUID(0, 11), "B", Map.of("A", 20, "B", 40, "C", 30, "D", 10),
                null, NOW.plusSeconds(3));
        when(audiences.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        return use;
    }

    @ParameterizedTest @ValueSource(strings = {"version", "timing", "clock"})
    void inconsistentAudienceOrEarlierAnswerClockCannotFinalize(String invalid) {
        var use = audience();
        if (invalid.equals("version")) ReflectionTestUtils.setField(use, "questionVersionId", new UUID(0, 12));
        if (invalid.equals("timing")) ReflectionTestUtils.setField(use, "timerEnabled", false);
        error(() -> service(NOW.plusSeconds(invalid.equals("clock") ? 2 : 5))
                .submit(principal, game.getId(), request, 1, "B"), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getScore()).isZero();
    }

    @Test void audienceAloneDoesNotEliminateAnOtherwiseWrongAnswer() {
        audience();
        var result = service(NOW.plusSeconds(5)).submit(principal, game.getId(), request, 1, "C");
        assertThat(result.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
        assertThat(game.getResult()).isEqualTo(GameSessionResult.LOST);
    }

}

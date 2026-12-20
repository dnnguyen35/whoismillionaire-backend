package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AudienceMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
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
import java.util.Optional;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AudienceServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GamePresentationCommandRepository commands = mock(GamePresentationCommandRepository.class);
    private final GameAudienceUseRepository uses = mock(GameAudienceUseRepository.class);
    private final GameFiftyFiftyUseRepository fifties = mock(GameFiftyFiftyUseRepository.class);
    private final AudienceDistributionService distribution = mock(AudienceDistributionService.class);
    private final GameAnswerRepository answers = mock(GameAnswerRepository.class);
    private final AudienceMapper mapper = Mappers.getMapper(AudienceMapper.class);
    private final Player player = new Player("Fifty guest", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(300000));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final UUID request = new UUID(0, 2);
    private final UUID version = new UUID(0, 11);
    private GameSession game;

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(distribution.generate("B", List.of())).thenReturn(poll());
        when(distribution.generate("B", List.of("A", "D"))).thenReturn(reduced());
        active(true);
    }

    private void active(boolean timed) {
        var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true), NOW);
        game = new GameSession(player, rules, timed, new UUID(0, 1), List.of(
                new QuestionSelectionCandidate(1, version, 1, 1, 1, "first"),
                new QuestionSelectionCandidate(2, new UUID(0, 12), 1, 2, 1, "second")), NOW);
        game.present(1, NOW, NOW.plusSeconds(10));
        game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(32) : null);
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
        when(games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), player.getId()))
                .thenReturn(Optional.of(new GameAnswerKey(1, version, "B", "Hidden explanation")));
        when(games.findQuestionByNumberAndPlayerId(game.getId(), player.getId(), 1))
                .thenReturn(Optional.of(new GameCurrentQuestion(1, version, 1, 1, "Saved question", "A", "B", "C", "D")));
    }

    private AudienceService service(Instant now) { return service(Clock.fixed(now, ZoneOffset.UTC)); }

    private AudienceService service(Clock clock) {
        var reconciliation = new GameReconciliationService(mock(LoginIdentityRepository.class), games, answers,
                new GameTimingService(), new GameScoringService(), clock);
        return new AudienceService(identities, families, credentials, games, commands, uses, fifties, distribution,
                new AudienceProjectionService(), mapper, reconciliation, clock);
    }

    private void error(Runnable action, ErrorCode expected) {
        var error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).isNotNull(); assertThat(error.getErrorCode()).isEqualTo(expected);
        verify(uses, never()).insert(any()); verify(commands, never()).insert(any());
        verifyNoInteractions(distribution);
    }

    private GameAudienceUse saved() {
        var use = new GameAudienceUse(game, version, "B", poll(), null, NOW.plusSeconds(3));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        return use;
    }

    private void presenting() {
        ReflectionTestUtils.setField(game, "phase", GameSessionPhase.PRESENTING);
        ReflectionTestUtils.setField(game, "answerStartedAt", null);
        ReflectionTestUtils.setField(game, "expiresAt", null);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void firstUseReturnsOriginalPollAndPersistsOriginalTimingWithServerClockUuid(boolean timed) {
        active(timed);
        Instant at = timed ? NOW.plusNanos(5123456789L) : NOW.plusSeconds(172800);
        var result = service(at).use(principal, game.getId(), request, 1);
        assertThat(result.sessionId()).isEqualTo(game.getId());
        assertThat(result.questionNumber()).isEqualTo(1);
        assertThat(result.questionVersionId()).isEqualTo(version);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(result.eliminatedOptions()).isEmpty();
        assertThat(result.percentages()).isEqualTo(poll());
        assertThat(result.usedAt()).isEqualTo(timed ? NOW.plusNanos(5123456000L) : at);
        assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(32) : null);
        assertThat(game.getScore()).isZero();
        var use = ArgumentCaptor.forClass(GameAudienceUse.class); verify(uses).insert(use.capture());
        assertThat(use.getValue().getId().version()).isEqualTo(7);
        assertThat(use.getValue().getId().getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
        var receipt = ArgumentCaptor.forClass(GamePresentationCommand.class); verify(commands).insert(receipt.capture());
        assertThat(receipt.getValue().getAudienceId()).isEqualTo(use.getValue().getId());
        assertThat(receipt.getValue().getRecordedAt()).isEqualTo(result.usedAt());
        assertThat(receipt.getValue().getExpiresAt()).isEqualTo(game.getExpiresAt());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void duePresentationActivatesAtSavedEndWithoutExtendingAnswerWindow(boolean timed) {
        active(timed); presenting();
        var result = service(NOW.plusSeconds(10)).use(principal, game.getId(), request, 1);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(game.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(40) : null);
    }

    @Test void unexpiredPresentationRequiresExplicitStart() {
        presenting();
        error(() -> service(NOW.plusSeconds(3)).use(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(game.getAnswerStartedAt()).isNull();
    }

    @Test void lastMicrosecondIsAllowedAndExactTimedExpiryIsNot() {
        error(() -> service(NOW.plusSeconds(32)).use(principal, game.getId(), request, 1), ErrorCode.GAME_ANSWER_EXPIRED);
        var result = service(NOW.plusSeconds(32).minusNanos(1000)).use(principal, game.getId(), request, 1);
        assertThat(result.usedAt()).isEqualTo(NOW.plusSeconds(32).minusNanos(1000));
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
    }

    @Test void onceUsedCannotBeDrawnAgainOnAnotherQuestion() {
        saved();
        game.applyAnswer(new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(4)));
        game.present(2, NOW.plusSeconds(5), NOW.plusSeconds(15));
        game.startAnswering(NOW.plusSeconds(6), NOW.plusSeconds(36));
        error(() -> service(NOW.plusSeconds(7)).use(principal, game.getId(), request, 2), ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(game.getScore()).isEqualTo(100);
    }

    @Test void replayAfterRunFinishedReturnsOriginalResultWithoutReadingAnswerOrReconciling() {
        var use = saved();
        when(commands.findBySessionIdAndRequestId(game.getId(), request))
                .thenReturn(Optional.of(GamePresentationCommand.audience(game, request, use)));
        game.applyAnswer(new GameAnswer(game, "C", "B", GameAnswerOutcome.WRONG, 0, 0, false, NOW.plusSeconds(4)));
        var result = service(NOW.plusSeconds(200)).use(principal, game.getId(), request, 1);
        assertThat(result).isEqualTo(mapper.toResponse(use));
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(game.getFinishedAt()).isEqualTo(NOW.plusSeconds(4));
        verifyNoInteractions(distribution, answers, fifties);
        verify(games, never()).findCurrentAnswerKeyByIdAndPlayerId(any(), any());
    }

    @ParameterizedTest @ValueSource(strings = {"question", "action"})
    void sameRequestWithDifferentPayloadOrActionConflicts(String changed) {
        var use = saved();
        var receipt = changed.equals("action")
                ? new GamePresentationCommand(game, request, GamePresentationAction.START_ANSWERING, NOW.plusSeconds(3))
                : GamePresentationCommand.audience(game, request, use);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request,
                changed.equals("question") ? 2 : 1), ErrorCode.REQUEST_ID_CONFLICT);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void missingOrMismatchedOutcomeCannotBeReplayed(boolean missing) {
        var use = saved();
        when(commands.findBySessionIdAndRequestId(game.getId(), request))
                .thenReturn(Optional.of(GamePresentationCommand.audience(game, request, use)));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(missing ? Optional.empty()
                : Optional.of(new GameAudienceUse(game, version, "B", poll(), null, NOW.plusSeconds(4))));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
    }

    @Test void wrongQuestionAndFinishedRunCannotConsumeHelp() {
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 2), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        game.applyAnswer(new GameAnswer(game, "C", "B", GameAnswerOutcome.WRONG, 0, 0, false, NOW.plusSeconds(4)));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void missingFrozenAnswerCannotConsumeHelp() {
        when(games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
    }

    @Test void currentBeforeUseReturnsNullAndDoesNotDrawOrCreateReceipts() {
        assertThat(service(NOW.plusSeconds(3)).current(principal, game.getId())).isNull();
        verifyNoInteractions(distribution, commands);
    }

    @Test void currentReloadReturnsSavedResultWithoutResettingWindow() {
        var use = saved();
        assertThat(service(NOW.plusSeconds(5)).current(principal, game.getId())).isEqualTo(mapper.toResponse(use));
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
        verifyNoInteractions(distribution, commands);
    }

    @Test void currentCannotMoveBeforeSavedUseTime() {
        saved();
        error(() -> service(NOW.plusSeconds(2)).current(principal, game.getId()), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
    }

    @Test void revokedFamilyDeniesReplayAndReloadBeforeReadingGame() {
        family.revoke(NOW.plusSeconds(1));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        error(() -> service(NOW.plusSeconds(5)).current(principal, game.getId()), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, commands, uses);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "fresh", "kind"})
    void missingOrWrongKindFamilyDeniesBeforeGameLookup(String invalid) {
        if (invalid.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (invalid.equals("fresh")) when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (invalid.equals("kind")) when(credentials.lockCurrentFamily(family.getId(), player.getId()))
                .thenReturn(Optional.of(new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600))));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, commands, uses);
    }

    @Test void familyExpiryWhileWaitingForGameIsRechecked() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).use(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, uses);
    }

    @Test void lockedCurrentAccountIsDeniedBeforeReadingReceipts() {
        var account = new Account("fifty@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
        ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED); player.linkAccount(account, NOW);
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, games, commands, uses);
    }

    @Test void foreignGameCannotReadOrUseAnOutcome() {
        error(() -> service(NOW.plusSeconds(5)).use(principal, new UUID(0, 999), request, 1), ErrorCode.GAME_SESSION_NOT_FOUND);
        error(() -> service(NOW.plusSeconds(5)).current(principal, new UUID(0, 999)), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(commands, uses);
    }

    @Test void malformedInputRejectsBeforeIdentityLock() {
        error(() -> service(NOW).use(principal, null, request, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).use(principal, game.getId(), null, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).use(principal, game.getId(), request, 101), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).current(principal, null), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, games, commands, uses);
    }

    @Test void backwardClockCannotUseHelpBeforeAnswerActivation() {
        error(() -> service(NOW.plusSeconds(1)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
    }
    private static Map<String, Integer> poll() { return Map.of("A", 20, "B", 40, "C", 30, "D", 10); }
    private static Map<String, Integer> reduced() { return Map.of("A", 0, "B", 60, "C", 40, "D", 0); }

    private GameFiftyFiftyUse fifty(Instant at) {
        var fifty = new GameFiftyFiftyUse(game, version, List.of("A", "D"), at);
        when(fifties.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(fifty));
        return fifty;
    }

    @Test void audienceAfterFiftyCapturesOnlyMatchingFrozenEliminationsAndOriginalPoll() {
        var fifty = fifty(NOW.plusSeconds(3));
        var result = service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1);
        assertThat(result.percentages()).isEqualTo(reduced());
        assertThat(result.eliminatedOptions()).containsExactly("A", "D");
        var captured = ArgumentCaptor.forClass(GameAudienceUse.class); verify(uses).insert(captured.capture());
        assertThat(captured.getValue().getFiftyFiftyId()).isEqualTo(fifty.getId());
        assertThat(captured.getValue().getPercentageA()).isZero();
        assertThat(captured.getValue().getPercentageB()).isEqualTo(60);
    }

    @Test void laterFiftyChangesOnlyCurrentProjectionWhileReplayRetainsOriginalPollAndSnapshot() {
        var original = saved();
        when(commands.findBySessionIdAndRequestId(game.getId(), request))
                .thenReturn(Optional.of(GamePresentationCommand.audience(game, request, original)));
        fifty(NOW.plusSeconds(4));
        var current = service(NOW.plusSeconds(5)).current(principal, game.getId());
        assertThat(current.percentages()).isEqualTo(Map.of("A", 0, "B", 58, "C", 42, "D", 0));
        assertThat(current.eliminatedOptions()).containsExactly("A", "D");
        assertThat(current.usedAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1)).isEqualTo(mapper.toResponse(original));
        assertThat(original.getPercentageA()).isEqualTo(20);
        assertThat(original.getPercentageB()).isEqualTo(40);
        assertThat(original.getFiftyFiftyId()).isNull();
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
        verifyNoInteractions(distribution);
    }

    private void nextQuestion() {
        game.applyAnswer(new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, false, NOW.plusSeconds(4)));
        game.present(2, NOW.plusSeconds(5), NOW.plusSeconds(15));
        game.startAnswering(NOW.plusSeconds(6), NOW.plusSeconds(36));
    }

    @Test void fiftyOnEarlierQuestionDoesNotEliminateLabelsWhenAudienceIsUsedOnNextQuestion() {
        fifty(NOW.plusSeconds(3)); nextQuestion();
        when(games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), player.getId()))
                .thenReturn(Optional.of(new GameAnswerKey(2, new UUID(0, 12), "B", "Hidden explanation")));
        var result = service(NOW.plusSeconds(7)).use(principal, game.getId(), request, 2);
        assertThat(result.questionNumber()).isEqualTo(2);
        assertThat(result.questionVersionId()).isEqualTo(new UUID(0, 12));
        assertThat(result.percentages()).isEqualTo(poll());
        assertThat(result.eliminatedOptions()).isEmpty();
    }

    @Test void fiftyOnLaterQuestionDoesNotProjectOriginalAudienceFromEarlierQuestion() {
        var original = saved(); nextQuestion();
        var fifty = new GameFiftyFiftyUse(game, new UUID(0, 12), List.of("A", "D"), NOW.plusSeconds(7));
        when(fifties.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(fifty));
        assertThat(service(NOW.plusSeconds(8)).current(principal, game.getId())).isEqualTo(mapper.toResponse(original));
        assertThat(game.getCurrentQuestionNumber()).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(strings = {"version", "timing", "clock"})
    void inconsistentFiftyBindingOrBackwardClockCannotGeneratePoll(String invalid) {
        var fifty = fifty(NOW.plusSeconds(invalid.equals("clock") ? 6 : 3));
        if (invalid.equals("version")) ReflectionTestUtils.setField(fifty, "questionVersionId", new UUID(0, 12));
        if (invalid.equals("timing")) ReflectionTestUtils.setField(fifty, "timerEnabled", false);
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void lostOrReplacedCapturedFiftySnapshotCannotFallBackToAnUnboundCurrentPoll(boolean missing) {
        var fifty = fifty(NOW.plusSeconds(2));
        var original = new GameAudienceUse(game, version, "B", reduced(), fifty, NOW.plusSeconds(3));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(original));
        when(fifties.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(missing ? Optional.empty()
                : Optional.of(new GameFiftyFiftyUse(game, version, List.of("A", "D"), NOW.plusSeconds(4))));
        error(() -> service(NOW.plusSeconds(5)).current(principal, game.getId()), ErrorCode.INTERNAL_ERROR);
    }

    @Test void currentWithCorruptSavedTimingFailsBeforeProjection() {
        var original = saved(); ReflectionTestUtils.setField(original, "timerEnabled", false);
        error(() -> service(NOW.plusSeconds(5)).current(principal, game.getId()), ErrorCode.INTERNAL_ERROR);
    }

}

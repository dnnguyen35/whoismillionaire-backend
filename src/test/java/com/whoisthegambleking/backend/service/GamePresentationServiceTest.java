package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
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
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GamePresentationServiceTest {
    private final PhoneFriendService phoneService = mock(PhoneFriendService.class);
    private final ExpertPanelService expertService = mock(ExpertPanelService.class);
    private final AudienceService audienceService = mock(AudienceService.class);
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GamePresentationCommandRepository commands = mock(GamePresentationCommandRepository.class);
    private final GameFiftyFiftyUseRepository fiftyFiftyUses = mock(GameFiftyFiftyUseRepository.class);
    private final GameAnswerRepository answers = mock(GameAnswerRepository.class);
    private final Player player = new Player("Guest", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(3600));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final UUID request = new UUID(0, 1);
    private GameSession game;
    private GameCurrentQuestion question;

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        setup(true);
    }

    private void setup(boolean timed) {
        var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(0, 30),
                new GameRuleRequest.Tier(1, 47), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false)), 12, 86400, true, true, true), NOW);
        UUID version = new UUID(0, 2);
        game = new GameSession(player, rules, timed, new UUID(0, 3),
                List.of(new QuestionSelectionCandidate(1, version, 2, 4, 1, "fixture")), NOW);
        when(games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), player.getId()))
                .thenReturn(Optional.of(new GameAnswerKey(1, version, "A", "Explanation")));
        question = new GameCurrentQuestion(1, version, 2, 4, "Saved question", "A", "B", "C", "D");
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
        when(games.findQuestionByNumberAndPlayerId(game.getId(), player.getId(), 1)).thenReturn(Optional.of(question));
    }

    private GamePresentationService service(Instant now) {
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
    }

    @Test void currentBeforeOpenDoesNotRevealQuestionOrStartClock() {
        var result = service(NOW.plusSeconds(100)).current(principal, game.getId());
        assertThat(result.phase()).isEqualTo(GameSessionPhase.CREATED);
        assertThat(result.question()).isNull(); assertThat(result.presentedAt()).isNull();
        assertThat(result.fiftyFifty().used()).isFalse();
        assertThat(result.audience().used()).isFalse();
        assertThat(result.audience().percentages()).isEmpty();
        assertThat(result.fiftyFifty().eliminatedOptions()).isEmpty();
        assertThat(game.getCurrentQuestionNumber()).isNull(); verifyNoInteractions(commands);
    }

    private GameFiftyFiftyUse usedOnActiveQuestion() {
        game.present(1, NOW, NOW.plusSeconds(12));
        game.startAnswering(NOW, NOW.plusSeconds(47));
        var use = new GameFiftyFiftyUse(game, question.questionVersionId(), List.of("B", "D"), NOW.plusSeconds(1));
        when(fiftyFiftyUses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        return use;
    }

    @Test void currentScopesSavedEliminationsToTheExactFrozenQuestion() {
        usedOnActiveQuestion();
        var result = service(NOW.plusSeconds(2)).current(principal, game.getId());
        assertThat(result.fiftyFifty().used()).isTrue();
        assertThat(result.fiftyFifty().eliminatedOptions()).containsExactly("B", "D");
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(47));
    }

    @ParameterizedTest @ValueSource(strings = {"question", "version"})
    void unrelatedSavedOutcomeRetainsConsumedStateButDoesNotEliminateCurrentLabels(String different) {
        var use = usedOnActiveQuestion();
        ReflectionTestUtils.setField(use, different.equals("question") ? "questionNumber" : "questionVersionId",
                different.equals("question") ? 2 : new UUID(0, 99));
        var result = service(NOW.plusSeconds(2)).current(principal, game.getId());
        assertThat(result.fiftyFifty().used()).isTrue();
        assertThat(result.fiftyFifty().eliminatedOptions()).isEmpty();
    }

    @Test void currentCannotReadFutureUseTimeAfterClockMovesBackward() {
        usedOnActiveQuestion();
        error(() -> service(NOW).current(principal, game.getId()), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void explicitOpenStartsBoundedPresentationAndStoresOriginalSafeOutcome(boolean timed) {
        setup(timed); Instant start = NOW.plusNanos(123456789);
        var result = service(start).open(principal, game.getId(), request, 1);
        assertThat(result.phase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(result.presentedAt()).isEqualTo(NOW.plusNanos(123456000));
        assertThat(result.presentationExpiresAt()).isEqualTo(result.presentedAt().plusSeconds(12));
        assertThat(result.answerStartedAt()).isNull(); assertThat(result.expiresAt()).isNull();
        assertThat(result.question().questionText()).isEqualTo("Saved question");
        var capture = ArgumentCaptor.forClass(GamePresentationCommand.class); verify(commands).insert(capture.capture());
        assertThat(capture.getValue().getId().version()).isEqualTo(7);
        assertThat(capture.getValue().getRecordedAt()).isEqualTo(result.presentedAt());
        assertThat(capture.getValue().getRequestId()).isEqualTo(request);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void earlyStartUsesSavedTierDurationWithoutAddingUnusedReadingTime(boolean timed) {
        setup(timed); game.present(1, NOW, NOW.plusSeconds(12));
        var result = service(NOW.plusSeconds(3)).startAnswering(principal, game.getId(), request, 1);
        assertThat(result.phase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(result.answerStartedAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(50) : null);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void lateReadUsesOldPresentationExpiryEvenAfterTimedAnswerDeadline(boolean timed) {
        setup(timed); game.present(1, NOW, NOW.plusSeconds(12));
        var result = service(NOW.plusSeconds(100)).current(principal, game.getId());
        assertThat(result.answerStartedAt()).isEqualTo(NOW.plusSeconds(12));
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(59) : null);
        assertThat(result.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        verifyNoInteractions(commands);
    }

    @Test void exactPresentationExpiryStartsAnswering() {
        game.present(1, NOW, NOW.plusSeconds(12));
        var result = service(NOW.plusSeconds(12)).startAnswering(principal, game.getId(), request, 1);
        assertThat(result.answerStartedAt()).isEqualTo(NOW.plusSeconds(12));
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(59));
    }

    @Test void openWithNewRequestWhilePresentingKeepsOldWindow() {
        game.present(1, NOW, NOW.plusSeconds(12));
        var result = service(NOW.plusSeconds(4)).open(principal, game.getId(), request, 1);
        assertThat(result.phase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(result.presentedAt()).isEqualTo(NOW);
        assertThat(result.presentationExpiresAt()).isEqualTo(NOW.plusSeconds(12));
    }

    @Test void newStartCommandWhileAlreadyAnsweringDoesNotResetDeadline() {
        game.present(1, NOW, NOW.plusSeconds(12)); game.startAnswering(NOW.plusSeconds(2), NOW.plusSeconds(49));
        var result = service(NOW.plusSeconds(40)).startAnswering(principal, game.getId(), request, 1);
        assertThat(result.answerStartedAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(49));
    }

    @Test void replayReturnsOriginalPresentationEvenWhenCurrentStateHasAdvanced() {
        game.present(1, NOW, NOW.plusSeconds(12));
        var saved = new GamePresentationCommand(game, request, GamePresentationAction.OPEN_QUESTION, NOW);
        game.startAnswering(NOW.plusSeconds(3), NOW.plusSeconds(50));
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(saved));
        var result = service(NOW.plusSeconds(100)).open(principal, game.getId(), request, 1);
        assertThat(result.phase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(result.answerStartedAt()).isNull(); assertThat(result.expiresAt()).isNull();
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(50));
        verify(commands, never()).insert(any());
    }

    @Test void reusedRequestWithDifferentActionIsConflictBeforeMutation() {
        game.present(1, NOW, NOW.plusSeconds(12));
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(
                new GamePresentationCommand(game, request, GamePresentationAction.OPEN_QUESTION, NOW)));
        error(() -> service(NOW.plusSeconds(20)).startAnswering(principal, game.getId(), request, 1), ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
    }

    @Test void reusedRequestWithDifferentQuestionIsConflict() {
        game.present(1, NOW, NOW.plusSeconds(12));
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(
                new GamePresentationCommand(game, request, GamePresentationAction.OPEN_QUESTION, NOW)));
        error(() -> service(NOW).open(principal, game.getId(), request, 2), ErrorCode.REQUEST_ID_CONFLICT);
    }

    @Test void startBeforeOpenIsConflict() {
        error(() -> service(NOW).startAnswering(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.CREATED);
    }

    @Test void openingFutureQuestionIsConflict() {
        error(() -> service(NOW).open(principal, game.getId(), request, 2), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void mismatchedCurrentQuestionIsConflict() {
        game.present(1, NOW, NOW.plusSeconds(12));
        error(() -> service(NOW).startAnswering(principal, game.getId(), request, 2), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void releasedGameCannotStartNewCommand() {
        ReflectionTestUtils.setField(game, "activePlayerId", null);
        error(() -> service(NOW).open(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
    }

    @Test void revokedFamilyIsRejectedBeforeAnyReceiptLookup() {
        family.revoke(NOW);
        error(() -> service(NOW).open(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, games);
    }

    @Test void foreignOrMissingGameReturnsNotFoundWithoutReceiptLookup() {
        UUID foreign = new UUID(0, 55);
        error(() -> service(NOW).open(principal, foreign, request, 1), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(commands);
    }

    @Test void lockedAccountDeniedBeforeReceiptLookup() {
        var account = new Account("fixture@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
        ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED); player.linkAccount(account, NOW);
        error(() -> service(NOW).open(principal, game.getId(), request, 1), ErrorCode.FORBIDDEN);
        verifyNoInteractions(commands, families, games);
    }

    @Test void foreignFamilyIsRejectedWithoutLockingIt() {
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service(NOW).open(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(credentials, commands, games);
    }

    @Test void expiryWhileWaitingForGameLockIsRechecked() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        var service = new GamePresentationService(identities, families, credentials, games, commands, fiftyFiftyUses, audienceService, phoneService, expertService,
                Mappers.getMapper(GamePresentationMapper.class), reconciliation(), clock);
        error(() -> service.open(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands);
    }

    @Test void missingFreshFamilyIsUnauthenticated() {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service(NOW).current(principal, game.getId()), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, games);
    }

    @Test void wrongFamilyKindIsUnauthenticated() {
        var wrong = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(wrong));
        error(() -> service(NOW).open(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, games);
    }

    @Test void backwardClockCannotResetSavedPresentation() {
        game.present(1, NOW.plusSeconds(10), NOW.plusSeconds(22));
        error(() -> service(NOW).current(principal, game.getId()), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getPresentedAt()).isEqualTo(NOW.plusSeconds(10));
    }

    @Test void invalidInputDoesNotLockIdentity() {
        error(() -> service(NOW).open(principal, game.getId(), null, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).open(principal, null, request, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).open(principal, game.getId(), request, 0), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, games, commands);
    }
    @ParameterizedTest @ValueSource(strings = {"same", "question", "version"})
    void currentScopesAudiencePercentagesButKeepsConsumedState(String scope) {
        game.present(1, NOW, NOW.plusSeconds(12));
        game.startAnswering(NOW, NOW.plusSeconds(47));
        var percentages = Map.of("A", 60, "B", 20, "C", 10, "D", 10);
        var poll = new AudienceResponse(game.getId(), scope.equals("question") ? 2 : 1,
                scope.equals("version") ? new UUID(0, 99) : question.questionVersionId(), true,
                percentages, List.of(), NOW.plusSeconds(1));
        when(audienceService.currentLocked(game, NOW.plusSeconds(2))).thenReturn(poll);
        var result = service(NOW.plusSeconds(2)).current(principal, game.getId());
        assertThat(result.audience().used()).isTrue();
        assertThat(result.audience().percentages()).isEqualTo(scope.equals("same") ? percentages : Map.of());
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(47));
    }

    @Test void presentationReceiptReplayNeverReadsLiveAudienceState() {
        var opened = service(NOW).open(principal, game.getId(), request, 1);
        var saved = new GamePresentationCommand(game, request, GamePresentationAction.OPEN_QUESTION, NOW);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(saved));
        var replay = service(NOW.plusSeconds(2)).open(principal, game.getId(), request, 1);
        assertThat(replay).isEqualTo(opened);
        assertThat(replay.audience()).isNull();
        verifyNoInteractions(audienceService);
    }

}

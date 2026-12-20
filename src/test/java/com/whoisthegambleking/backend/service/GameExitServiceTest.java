package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameExitMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GameExitServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GamePresentationCommandRepository commands = mock(GamePresentationCommandRepository.class);
    private final GameReconciliationService reconciliation = mock(GameReconciliationService.class);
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
        var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(900L, false)), 10, 120, true, true, true), NOW);
        game = new GameSession(player, rules, timed, new UUID(0, 3),
                List.of(new QuestionSelectionCandidate(1, new UUID(0, 11), 1, 1, 1, "first"),
                        new QuestionSelectionCandidate(2, new UUID(0, 12), 1, 2, 1, "second"),
                        new QuestionSelectionCandidate(3, new UUID(0, 13), 1, 3, 1, "third")), NOW);
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
    }

    private void between() {
        for (int n = 1; n <= 2; n++) {
            game.present(n, NOW.plusSeconds(n), NOW.plusSeconds(n + 10));
            game.startAnswering(NOW.plusSeconds(n), game.isTimerEnabled() ? NOW.plusSeconds(n + 30) : null);
            game.applyAnswer(new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT,
                    n == 1 ? 100 : 300, 100, false, NOW.plusSeconds(n)));
        }
    }

    private GameExitService service(Instant now) { return service(Clock.fixed(now, ZoneOffset.UTC)); }
    private GameExitService service(Clock clock) {
        var timing = new GameTimingService();
        return new GameExitService(identities, families, credentials, games, commands,
                new GameStoppingService(timing), new GameAbandonmentService(timing), reconciliation,
                Mappers.getMapper(GameExitMapper.class), clock);
    }

    private void error(Runnable action, ErrorCode code) {
        assertThat(catchThrowableOfType(AppException.class, action::run).getErrorCode()).isEqualTo(code);
        verify(commands, never()).insert(any());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void stopKeepsReachedTotalAndCapturesImmutableNonWinningResult(boolean timed) {
        setup(timed); between(); var now = NOW.plusSeconds(100).plusNanos(123456789);
        var result = service(now).stop(principal, game.getId(), request);
        assertThat(result.result()).isEqualTo(GameSessionResult.STOPPED);
        assertThat(result.score()).isEqualTo(300); assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(result.lastAnsweredAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(result.finishedAt()).isEqualTo(now.truncatedTo(ChronoUnit.MICROS));
        assertThat(game.getActivePlayerId()).isNull(); assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        var saved = ArgumentCaptor.forClass(GamePresentationCommand.class); verify(commands).insert(saved.capture());
        assertThat(saved.getValue().getExitFromPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(saved.getValue().getScore()).isEqualTo(300);
        assertThat(saved.getValue().getId().version()).isEqualTo(7);
        verify(reconciliation).reconcileLocked(game, now.truncatedTo(ChronoUnit.MICROS));
    }

    @Test void createdAbandonmentHasNoQuestionOrAnswerAndZeroGuarantee() {
        var result = service(NOW).abandon(principal, game.getId(), request);
        assertThat(result.result()).isEqualTo(GameSessionResult.ABANDONED);
        assertThat(result.score()).isZero(); assertThat(result.questionNumber()).isNull();
        assertThat(result.lastAnsweredAt()).isNull(); assertThat(game.getActivePlayerId()).isNull();
    }

    @Test void replayUsesOriginalReceiptRatherThanLiveScoresAndNeverReconcilesOrWritesAgain() {
        between(); var first = service(NOW.plusSeconds(5)).stop(principal, game.getId(), request);
        var saved = ArgumentCaptor.forClass(GamePresentationCommand.class); verify(commands).insert(saved.capture());
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(saved.getValue()));
        ReflectionTestUtils.setField(game, "score", 999L);
        ReflectionTestUtils.setField(game, "finishedAt", NOW.plusSeconds(6));
        clearInvocations(commands, reconciliation);
        assertThat(service(NOW.plusSeconds(1000)).stop(principal, game.getId(), request)).isEqualTo(first);
        verifyNoInteractions(reconciliation); verify(commands, never()).insert(any());
    }

    @ParameterizedTest @ValueSource(strings = {"action", "timing"})
    void changedActionOrInconsistentSavedTimingCannotReplay(String change) {
        var from = game.getPhase(); game.finishAbandoned(NOW);
        var saved = GamePresentationCommand.exit(game, request, from);
        if (change.equals("timing")) ReflectionTestUtils.setField(saved, "timerEnabled", false);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(saved));
        error(() -> {
            if (change.equals("action")) service(NOW).stop(principal, game.getId(), request);
            else service(NOW).abandon(principal, game.getId(), request);
        }, change.equals("action") ? ErrorCode.REQUEST_ID_CONFLICT : ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(reconciliation);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "locked-family", "type", "revoked", "expired"})
    void invalidFamilyCannotReadReceiptsOrResults(String invalid) {
        if (invalid.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (invalid.equals("locked-family")) when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (invalid.equals("type")) when(credentials.lockCurrentFamily(family.getId(), player.getId()))
                .thenReturn(Optional.of(new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600))));
        if (invalid.equals("revoked")) family.revoke(NOW);
        error(() -> service(invalid.equals("expired") ? NOW.plusSeconds(3600) : NOW)
                .abandon(principal, game.getId(), request), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, commands, reconciliation);
    }

    @Test void lockedAccountCannotReplayEvenAValidReceipt() {
        var account = new Account("exit@example.test", "hash", AccountRole.PLAYER, NOW);
        player.linkAccount(account, NOW); ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
        error(() -> service(NOW).abandon(principal, game.getId(), request), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, games, commands, reconciliation);
    }

    @Test void expiryDuringRootWaitIsRecheckedBeforeReceiptLookup() {
        Clock clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW.plusSeconds(3600));
        error(() -> service(clock).abandon(principal, game.getId(), request), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(commands, reconciliation);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.CREATED);
    }

    @Test void foreignOrMissingGameCannotReadReceiptOrResult() {
        error(() -> service(NOW).result(principal, new UUID(0, 99)), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(commands, reconciliation);
    }

    @Test void invalidInputNeverLocksAnIdentity() {
        error(() -> service(NOW).stop(principal, null, request), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).abandon(principal, game.getId(), null), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).result(principal, null), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, families, credentials, games, reconciliation);
    }

    @Test void stopOutsideBetweenQuestionsAndBackwardClockRejectWithoutMutation() {
        error(() -> service(NOW).stop(principal, game.getId(), request), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        ReflectionTestUtils.setField(game, "createdAt", NOW.plusSeconds(1));
        error(() -> service(NOW).abandon(principal, game.getId(), request), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getResult()).isNull(); assertThat(game.getActivePlayerId()).isEqualTo(player.getId());
    }
}

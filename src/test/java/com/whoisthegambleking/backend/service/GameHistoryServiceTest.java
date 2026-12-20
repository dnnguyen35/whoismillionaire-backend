package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameExitMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GameHistoryServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameExitMapper mapper = Mappers.getMapper(GameExitMapper.class);
    private final Player player = new Player("History guest", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(games.findHistoryByPlayerId(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(call -> new PageImpl<GameSessionResultSnapshot>(List.of(), PageRequest.of(call.getArgument(3), call.getArgument(4)), 0));
    }

    private GameHistoryService service(Clock clock) { return new GameHistoryService(identities, families, credentials, games, mapper, clock); }
    private GameHistoryService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    private GameSessionResultSnapshot result(long id, boolean timed, GameSessionResult outcome) {
        boolean won = outcome == GameSessionResult.WON;
        return new GameSessionResultSnapshot(new UUID(0, id), new UUID(0, 10), GameMode.CHALLENGE, timed, outcome,
                won ? 2 : null, won ? 300 : 0, won ? 100 : 0, NOW.minusSeconds(20), won ? NOW.minusSeconds(10) : null,
                NOW.minusSeconds(10));
    }

    @Test void returnsSafeMappedResultsAndPageMetadataForTheLockedOwner() {
        var won = result(1, true, GameSessionResult.WON); var abandoned = result(2, false, GameSessionResult.ABANDONED);
        when(games.findHistoryByPlayerId(player.getId(), null, null, 1, 2))
                .thenReturn(new PageImpl<>(List.of(won, abandoned), PageRequest.of(1, 2), 6));
        var response = service().list(principal, null, null, 1, 2);
        assertThat(response.page()).isEqualTo(1); assertThat(response.size()).isEqualTo(2);
        assertThat(response.totalElements()).isEqualTo(6); assertThat(response.totalPages()).isEqualTo(3);
        assertThat(response.content()).hasSize(2);
        var first = response.content().getFirst(); var second = response.content().get(1);
        assertThat(first.sessionId()).isEqualTo(won.sessionId()); assertThat(first.ruleSetId()).isEqualTo(won.ruleSetId());
        assertThat(first.mode()).isEqualTo(GameMode.CHALLENGE); assertThat(first.timerEnabled()).isTrue();
        assertThat(first.result()).isEqualTo(GameSessionResult.WON); assertThat(first.won()).isTrue();
        assertThat(first.score()).isEqualTo(300); assertThat(first.guaranteedScore()).isEqualTo(100);
        assertThat(first.finishedAt()).isEqualTo(won.finishedAt()); assertThat(first.createdAt()).isEqualTo(won.createdAt());
        assertThat(second.sessionId()).isEqualTo(abandoned.sessionId()); assertThat(second.timerEnabled()).isFalse();
        assertThat(second.won()).isFalse(); assertThat(second.questionNumber()).isNull(); assertThat(second.score()).isZero();
        verify(games).findHistoryByPlayerId(player.getId(), null, null, 1, 2);
    }

    @Test void emptyHistoryRetainsTheMaximumValidPageBounds() {
        var response = service().list(principal, null, null, 10000, 100);
        assertThat(response.content()).isEmpty(); assertThat(response.totalElements()).isZero();
        assertThat(response.page()).isEqualTo(10000); assertThat(response.size()).isEqualTo(100);
    }

    @Test void typedTimingAndResultFiltersAreForwardedWithoutChangingTheOwner() {
        var stopped = result(3, false, GameSessionResult.STOPPED);
        when(games.findHistoryByPlayerId(player.getId(), false, GameSessionResult.STOPPED, 0, 100))
                .thenReturn(new PageImpl<>(List.of(stopped), PageRequest.of(0, 100), 1));
        var response = service().list(principal, false, GameSessionResult.STOPPED, 0, 100);
        assertThat(response.totalElements()).isEqualTo(1);
        assertThat(response.content().getFirst().result()).isEqualTo(GameSessionResult.STOPPED);
        verify(games).findHistoryByPlayerId(player.getId(), false, GameSessionResult.STOPPED, 0, 100);
    }

    @ParameterizedTest @CsvSource({"-1,20", "10001,20", "0,0", "0,101"})
    void invalidPageCriteriaReturnTheApplicationFilterErrorBeforeQuerying(int page, int size) {
        error(() -> service().list(principal, null, null, page, size), ErrorCode.INVALID_FILTER);
        verifyNoInteractions(games);
    }

    @Test void currentIdentityRejectionPrecedesFilterValidationAndAnyHistoryRead() {
        when(identities.lock(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        error(() -> service().list(null, null, null, -1, 0), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(families, credentials, games);
    }

    @Test void aLockedLinkedAccountCannotReadEvenWithOtherwiseValidCredentials() {
        var account = new Account("history-locked@example.test", "fixture-hash", AccountRole.PLAYER, NOW.minusSeconds(30));
        account.changeStatus(AccountStatus.LOCKED, NOW); player.linkAccount(account, NOW);
        var linked = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.PLAYER);
        when(identities.lock(linked)).thenReturn(player);
        error(() -> service().list(linked, null, null, 0, 20), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, games);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "refresh"})
    void missingOwnedFamilyRejectsBeforeReadingHistory(String missing) {
        if (missing.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        else when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service().list(principal, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games);
    }

    @Test void aFreshFamilyWithADifferentPrincipalKindCannotAuthorizeHistory() {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(
                new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(30), NOW.plusSeconds(60))));
        error(() -> service().list(principal, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games);
    }

    @ParameterizedTest @ValueSource(strings = {"expired", "future", "revoked"})
    void inactiveFamilyRejectsAtTheExactExpiryOrBeforeCreation(String boundary) {
        if (boundary.equals("revoked")) family.revoke(NOW.minusSeconds(1));
        var at = boundary.equals("expired") ? family.getExpiresAt() : boundary.equals("future") ? family.getCreatedAt().minusNanos(1) : NOW;
        error(() -> service(Clock.fixed(at, ZoneOffset.UTC)).list(principal, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games);
    }

    @Test void expiryDuringQueryAndMappingDoesNotReturnAnAuthorizedLookingPage() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).list(principal, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verify(games).findHistoryByPlayerId(player.getId(), null, null, 0, 20);
    }

    @Test void clockCannotMoveBackwardDuringTheReadEvenWhileTheFamilyRemainsActive() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW.minusSeconds(1));
        error(() -> service(clock).list(principal, null, null, 0, 20), ErrorCode.INTERNAL_ERROR);
    }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerAchievementMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.PlayerAchievementSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlayerAchievementServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final PlayerAchievementMapper mapper = Mappers.getMapper(PlayerAchievementMapper.class);
    private final Player player = new Player("History guest", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(games.findAchievementsByPlayerId(player.getId())).thenReturn(List.of());
    }

    private PlayerAchievementService service(Clock clock) { return new PlayerAchievementService(identities, families, credentials, games, mapper, clock); }
    private PlayerAchievementService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    @Test void separatesTimingAndRuleLaddersWithoutComparingTheirBestScores() {
        var first = new UUID(0, 10); var second = new UUID(0, 20);
        when(games.findAchievementsByPlayerId(player.getId())).thenReturn(List.of(
                new PlayerAchievementSnapshot(first, 2, true, 8, 2, 300),
                new PlayerAchievementSnapshot(second, 3, true, 5, 0, 1000),
                new PlayerAchievementSnapshot(first, 2, false, 4, 3, 300)));
        var response = service().summary(principal);
        assertThat(response).hasSize(2);
        var timed = response.getFirst(); var untimed = response.get(1);
        assertThat(timed.timerEnabled()).isTrue(); assertThat(timed.completedCount()).isEqualTo(13);
        assertThat(timed.winCount()).isEqualTo(2);
        assertThat(timed.rules()).hasSize(2);
        assertThat(timed.rules().getFirst().ruleSetId()).isEqualTo(first);
        assertThat(timed.rules().getFirst().questionCount()).isEqualTo(2);
        assertThat(timed.rules().getFirst().completedCount()).isEqualTo(8);
        assertThat(timed.rules().getFirst().winCount()).isEqualTo(2);
        assertThat(timed.rules().getFirst().bestScore()).isEqualTo(300);
        assertThat(timed.rules().get(1).ruleSetId()).isEqualTo(second);
        assertThat(timed.rules().get(1).questionCount()).isEqualTo(3);
        assertThat(timed.rules().get(1).bestScore()).isEqualTo(1000);
        assertThat(untimed.timerEnabled()).isFalse(); assertThat(untimed.completedCount()).isEqualTo(4);
        assertThat(untimed.winCount()).isEqualTo(3); assertThat(untimed.rules()).hasSize(1);
        verify(games).findAchievementsByPlayerId(player.getId());
    }

    @Test void emptyHistoryReturnsBothLabelledGroupsWithZeroCountsAndNoBestScore() {
        var response = service().summary(principal);
        assertThat(response).extracting(r -> r.timerEnabled()).containsExactly(true, false);
        assertThat(response).allSatisfy(group -> {
            assertThat(group.completedCount()).isZero(); assertThat(group.winCount()).isZero();
            assertThat(group.rules()).isEmpty();
        });
    }

    @Test void untimedOnlyHistoryDoesNotCreateATimedRuleOrMixCounts() {
        when(games.findAchievementsByPlayerId(player.getId())).thenReturn(List.of(
                new PlayerAchievementSnapshot(new UUID(0, 10), 2, false, 1, 0, 0)));
        var response = service().summary(principal);
        assertThat(response.getFirst().rules()).isEmpty();
        assertThat(response.getFirst().completedCount()).isZero();
        assertThat(response.get(1).completedCount()).isEqualTo(1);
        assertThat(response.get(1).winCount()).isZero();
        assertThat(response.get(1).rules().getFirst().bestScore()).isZero();
    }

    @Test void currentIdentityRejectionPrecedesAnySummaryRead() {
        when(identities.lock(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        error(() -> service().summary(null), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(families, credentials, games);
    }

    @Test void aLockedLinkedAccountCannotReadEvenWithOtherwiseValidCredentials() {
        var account = new Account("history-locked@example.test", "fixture-hash", AccountRole.PLAYER, NOW.minusSeconds(30));
        account.changeStatus(AccountStatus.LOCKED, NOW); player.linkAccount(account, NOW);
        var linked = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.PLAYER);
        when(identities.lock(linked)).thenReturn(player);
        error(() -> service().summary(linked), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, games);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "refresh"})
    void missingOwnedFamilyRejectsBeforeReadingSummary(String missing) {
        if (missing.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        else when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service().summary(principal), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games);
    }

    @Test void aFreshFamilyWithADifferentPrincipalKindCannotAuthorizeSummary() {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(
                new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(30), NOW.plusSeconds(60))));
        error(() -> service().summary(principal), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games);
    }

    @ParameterizedTest @ValueSource(strings = {"expired", "future", "revoked"})
    void inactiveFamilyRejectsAtTheExactExpiryOrBeforeCreation(String boundary) {
        if (boundary.equals("revoked")) family.revoke(NOW.minusSeconds(1));
        var at = boundary.equals("expired") ? family.getExpiresAt() : boundary.equals("future") ? family.getCreatedAt().minusNanos(1) : NOW;
        error(() -> service(Clock.fixed(at, ZoneOffset.UTC)).summary(principal), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games);
    }

    @Test void expiryDuringQueryAndMappingRejectsTheSummary() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).summary(principal), ErrorCode.UNAUTHENTICATED);
        verify(games).findAchievementsByPlayerId(player.getId());
    }

    @Test void clockCannotMoveBackwardDuringTheReadEvenWhileTheFamilyRemainsActive() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW.minusSeconds(1));
        error(() -> service(clock).summary(principal), ErrorCode.INTERNAL_ERROR);
    }
}

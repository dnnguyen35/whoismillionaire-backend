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
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.LeaderboardRepository;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.LeaderboardMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.LeaderboardEntrySnapshot;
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
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LeaderboardServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final LeaderboardRepository boards = mock(LeaderboardRepository.class);
    private final GameRuleActivationRepository activations = mock(GameRuleActivationRepository.class);
    private final GameRuleRepository rules = mock(GameRuleRepository.class);
    private final GameRuleSet rule = rule(true, true, false);
    private final LeaderboardMapper mapper = Mappers.getMapper(LeaderboardMapper.class);
    private final Player player = new Player("History guest", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(activations.findCurrentRuleSetId(GameMode.CHALLENGE)).thenReturn(Optional.of(rule.getId()));
        when(rules.findById(rule.getId())).thenReturn(Optional.of(rule));
        when(boards.findPage(any(), anyBoolean(), any(), any(), anyInt(), anyInt()))
                .thenAnswer(call -> new PageImpl<LeaderboardEntrySnapshot>(List.of(), PageRequest.of(call.getArgument(4), call.getArgument(5)), 0));
    }

    private LeaderboardService service(Clock clock) { return new LeaderboardService(identities, families, credentials, new LeaderboardCriteriaService(clock), activations, rules, boards, mapper, clock); }
    private LeaderboardService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    private GameRuleSet rule(boolean timed, boolean untimed, boolean defaultTimed) {
        return new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, timed, untimed, defaultTimed), NOW.minusSeconds(60));
    }

    private LeaderboardEntrySnapshot entry(long rank) {
        return new LeaderboardEntrySnapshot(new UUID(0, 100), rank, new UUID(0, 200), "Ranked player",
                AvatarCode.AVATAR_02, Long.MAX_VALUE, NOW.minusSeconds(10));
    }

    @Test void defaultBoardUsesCurrentRuleTimedAllTimeAndSafeMappedRowsEvenWhenCreationDefaultIsUntimed() {
        when(boards.findPage(rule.getId(), true, null, null, 0, 20))
                .thenReturn(new PageImpl<>(List.of(entry(1)), PageRequest.of(0, 20), 1));
        var response = service().list(principal, null, null, null, null, null);
        assertThat(rule.isDefaultTimerEnabled()).isFalse();
        assertThat(response.mode()).isEqualTo(GameMode.CHALLENGE); assertThat(response.ruleSetId()).isEqualTo(rule.getId());
        assertThat(response.questionCount()).isEqualTo(1); assertThat(response.timerEnabled()).isTrue();
        assertThat(response.period()).isEqualTo(LeaderboardPeriod.ALL_TIME);
        assertThat(response.timeZone()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(response.periodStart()).isNull(); assertThat(response.periodEnd()).isNull();
        var page = response.entries(); assertThat(page.page()).isZero(); assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalElements()).isEqualTo(1); assertThat(page.totalPages()).isEqualTo(1);
        var row = page.content().getFirst(); assertThat(row.rank()).isEqualTo(1);
        assertThat(row.playerId()).isEqualTo(new UUID(0, 200)); assertThat(row.nickname()).isEqualTo("Ranked player");
        assertThat(row.avatarCode()).isEqualTo(AvatarCode.AVATAR_02); assertThat(row.score()).isEqualTo(Long.MAX_VALUE);
        assertThat(row.finishedAt()).isEqualTo(NOW.minusSeconds(10));
        verify(boards).findPage(rule.getId(), true, null, null, 0, 20);
    }

    @Test void explicitHistoricalUntimedBoardForwardsResolvedWeekAndPageWithoutConsultingActivation() {
        var old = rule(true, true, true); when(rules.findById(old.getId())).thenReturn(Optional.of(old));
        var start = Instant.parse("2026-12-06T17:00:00Z"); var end = Instant.parse("2026-12-13T17:00:00Z");
        when(boards.findPage(old.getId(), false, start, end, 1, 1))
                .thenReturn(new PageImpl<>(List.of(entry(2)), PageRequest.of(1, 1), 3));
        var response = service().list(principal, old.getId(), false, LeaderboardPeriod.WEEK, 1, 1);
        assertThat(response.ruleSetId()).isEqualTo(old.getId()); assertThat(response.timerEnabled()).isFalse();
        assertThat(response.period()).isEqualTo(LeaderboardPeriod.WEEK);
        assertThat(response.periodStart()).isEqualTo(start); assertThat(response.periodEnd()).isEqualTo(end);
        assertThat(response.entries().page()).isEqualTo(1); assertThat(response.entries().size()).isEqualTo(1);
        assertThat(response.entries().totalElements()).isEqualTo(3); assertThat(response.entries().totalPages()).isEqualTo(3);
        assertThat(response.entries().content().getFirst().rank()).isEqualTo(2);
        verifyNoInteractions(activations); verify(boards).findPage(old.getId(), false, start, end, 1, 1);
    }

    @Test void emptySupportedBoardRetainsMetadataAndMaximumValidPageRatherThanReturningNotFound() {
        var response = service().list(principal, null, null, null, 10000, 100);
        assertThat(response.ruleSetId()).isEqualTo(rule.getId()); assertThat(response.entries().page()).isEqualTo(10000);
        assertThat(response.entries().size()).isEqualTo(100); assertThat(response.entries().content()).isEmpty();
        assertThat(response.entries().totalElements()).isZero(); assertThat(response.entries().totalPages()).isZero();
    }

    @Test void invalidCriteriaAreTranslatedByExistingPolicyAfterAuthorizationBeforeAnyRuleOrBoardLookup() {
        error(() -> service().list(principal, null, null, null, -1, 20), ErrorCode.INVALID_FILTER);
        verifyNoInteractions(activations, rules, boards);
    }

    @Test void missingDefaultRuleUsesTheExistingUnavailableErrorWithoutInventingOrSelectingAnotherRule() {
        when(activations.findCurrentRuleSetId(GameMode.CHALLENGE)).thenReturn(Optional.empty());
        error(() -> service().list(principal, null, null, null, null, null), ErrorCode.GAME_RULE_UNAVAILABLE);
        verifyNoInteractions(rules, boards);
    }

    @Test void anUnknownExplicitRuleUsesTheExistingNotFoundErrorAndDoesNotFallBackToActivation() {
        UUID unknown = new UUID(0, 999);
        error(() -> service().list(principal, unknown, null, null, null, null), ErrorCode.GAME_RULE_NOT_FOUND);
        verifyNoInteractions(activations, boards);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void unsupportedSelectedTimingDoesNotSilentlySwitchToTheRulesSupportedDefault(boolean timed) {
        var unsupported = rule(!timed, timed, !timed);
        when(rules.findById(unsupported.getId())).thenReturn(Optional.of(unsupported));
        error(() -> service().list(principal, unsupported.getId(), timed, null, null, null), ErrorCode.GAME_TIMER_NOT_SUPPORTED);
        verifyNoInteractions(boards);
    }

    @Test void currentIdentityRejectionPrecedesFilterValidationAndAnyHistoryRead() {
        when(identities.lock(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        error(() -> service().list(null, null, null, null, -1, 0), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(families, credentials, activations, rules, boards);
    }

    @Test void aLockedLinkedAccountCannotReadEvenWithOtherwiseValidCredentials() {
        var account = new Account("history-locked@example.test", "fixture-hash", AccountRole.PLAYER, NOW.minusSeconds(30));
        account.changeStatus(AccountStatus.LOCKED, NOW); player.linkAccount(account, NOW);
        var linked = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.PLAYER);
        when(identities.lock(linked)).thenReturn(player);
        error(() -> service().list(linked, null, null, null, 0, 20), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, activations, rules, boards);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "refresh"})
    void missingOwnedFamilyRejectsBeforeReadingLeaderboard(String missing) {
        if (missing.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        else when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service().list(principal, null, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(activations, rules, boards);
    }

    @Test void aFreshFamilyWithADifferentPrincipalKindCannotAuthorizeLeaderboard() {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(
                new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(30), NOW.plusSeconds(60))));
        error(() -> service().list(principal, null, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(activations, rules, boards);
    }

    @ParameterizedTest @ValueSource(strings = {"expired", "future", "revoked"})
    void inactiveFamilyRejectsAtTheExactExpiryOrBeforeCreation(String boundary) {
        if (boundary.equals("revoked")) family.revoke(NOW.minusSeconds(1));
        var at = boundary.equals("expired") ? family.getExpiresAt() : boundary.equals("future") ? family.getCreatedAt().minusNanos(1) : NOW;
        error(() -> service(Clock.fixed(at, ZoneOffset.UTC)).list(principal, null, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(activations, rules, boards);
    }

    @Test void expiryDuringQueryAndMappingDoesNotReturnAnAuthorizedLookingPage() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW, family.getExpiresAt());
        error(() -> service(clock).list(principal, null, null, null, 0, 20), ErrorCode.UNAUTHENTICATED);
        verify(boards).findPage(rule.getId(), true, null, null, 0, 20);
    }

    @Test void clockCannotMoveBackwardDuringTheReadEvenWhileTheFamilyRemainsActive() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW.minusSeconds(1));
        error(() -> service(clock).list(principal, null, null, null, 0, 20), ErrorCode.INTERNAL_ERROR);
    }
}

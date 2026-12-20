package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.AdminStatisticsResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdminStatisticsMapper;
import com.whoisthegambleking.backend.repository.AdminStatisticsRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.AdminStatisticsSnapshot;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminStatisticsServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-14T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameRuleRepository rules = mock(GameRuleRepository.class);
    private final AdminStatisticsRepository statistics = mock(AdminStatisticsRepository.class);
    private final AdminStatisticsMapper mapper = Mappers.getMapper(AdminStatisticsMapper.class);
    private final Player player = new Player("Statistics admin", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final Account account = new Account("statistics@example.test", "fixture-hash", AccountRole.ADMIN, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(30), NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.ADMIN);

    @BeforeEach void eligible() {
        player.linkAccount(account, NOW.minusSeconds(60));
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(statistics.aggregate(any(), any(), any())).thenReturn(List.of(
                new AdminStatisticsSnapshot(true, 1, 20, 2, 3, 4, 5, 6, 24, 7, 8, 9, 46, 10, 11, 12, 13, Long.MAX_VALUE, 29, 14, 15),
                new AdminStatisticsSnapshot(false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)));
    }

    private AdminStatisticsService service(Clock clock) {
        return new AdminStatisticsService(identities, families, credentials, new AdminStatisticsCriteriaService(clock),
                rules, statistics, mapper, clock);
    }
    private AdminStatisticsService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private void error(Runnable action, ErrorCode expected) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(expected);
    }

    @Test void defaultsMapEveryDistinctCountAndMetadataWithoutLookingUpAnActiveRule() {
        var response = service().get(principal, null, null);
        assertThat(response.mode()).isEqualTo(GameMode.CHALLENGE);
        assertThat(response.ruleSetId()).isNull(); assertThat(response.period()).isEqualTo(AdminStatisticsPeriod.ALL_TIME);
        assertThat(response.timeZone()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(response.periodStart()).isNull(); assertThat(response.periodEnd()).isNull();
        assertThat(response.generatedAt()).isEqualTo(NOW);
        assertThat(response.timings()).extracting(AdminStatisticsResponse.Timing::timerEnabled).containsExactly(true, false);
        var row = response.timings().getFirst();
        assertThat(row.sessions()).isEqualTo(new AdminStatisticsResponse.Sessions(1, 20, 2, 3, 4, 5, 6));
        assertThat(row.answers()).isEqualTo(new AdminStatisticsResponse.Answers(24, 7, 8, 9));
        assertThat(row.lifelines()).isEqualTo(new AdminStatisticsResponse.Lifelines(46, 10, 11, 12, 13));
        assertThat(row.reports()).isEqualTo(new AdminStatisticsResponse.Reports(Long.MAX_VALUE, 29, 14, 15));
        assertThat(response.timings().getLast().sessions().created()).isZero();
        verify(statistics).aggregate(null, null, null); verifyNoInteractions(rules);
    }

    @Test void explicitRuleAndCalendarForwardExactlyWithoutRequiringActivationOrTimingSupport() {
        var rule = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, false, true), NOW);
        when(rules.findById(rule.getId())).thenReturn(Optional.of(rule));
        var response = service().get(principal, rule.getId(), AdminStatisticsPeriod.DAY);
        assertThat(response.ruleSetId()).isEqualTo(rule.getId());
        assertThat(response.periodStart()).isEqualTo(Instant.parse("2026-12-13T17:00:00Z"));
        assertThat(response.periodEnd()).isEqualTo(Instant.parse("2026-12-14T17:00:00Z"));
        assertThat(response.timings()).hasSize(2);
        verify(statistics).aggregate(rule.getId(), response.periodStart(), response.periodEnd());
    }

    @Test void unknownRuleRejectsBeforeAggregate() {
        var unknown = new UUID(0, 999);
        error(() -> service().get(principal, unknown, null), ErrorCode.GAME_RULE_NOT_FOUND);
        verifyNoInteractions(statistics);
    }

    @Test void missingIdentityRejectsBeforeScopeOrFamilyReads() {
        when(identities.lock(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        error(() -> service().get(null, new UUID(0, 999), null), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(families, credentials, rules, statistics);
    }

    @ParameterizedTest @ValueSource(strings = {"guest", "tokenRole", "currentRole", "locked"})
    void adminRequiresAccountPrincipalBothAdminRolesAndActivePersistedAccount(String changed) {
        var actor = principal;
        if (changed.equals("guest")) actor = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
        if (changed.equals("tokenRole")) actor = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.PLAYER);
        if (changed.equals("currentRole")) {
            var current = new Player("Demoted", AvatarCode.AVATAR_01, NOW);
            current.linkAccount(new Account("demoted@example.test", "hash", AccountRole.PLAYER, NOW), NOW);
            when(identities.lock(actor)).thenReturn(current);
        } else when(identities.lock(actor)).thenReturn(player);
        if (changed.equals("locked")) account.changeStatus(AccountStatus.LOCKED, NOW);
        var denied = actor;
        error(() -> service().get(denied, null, null), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, rules, statistics);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "locked"})
    void bothFamilyDiscoveryAndFreshOwnedLockAreRequired(String missing) {
        if (missing.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        else when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        error(() -> service().get(principal, null, null), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(rules, statistics);
    }

    @ParameterizedTest @ValueSource(strings = {"kind", "revoked", "expired", "future"})
    void refreshedFamilyMustBeAccountAndActiveAtCapturedTime(String changed) {
        if (changed.equals("kind")) when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(
                new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(60))));
        if (changed.equals("revoked")) family.revoke(NOW);
        var at = changed.equals("expired") ? family.getExpiresAt() : changed.equals("future") ? family.getCreatedAt().minusNanos(1) : NOW;
        error(() -> service(Clock.fixed(at, ZoneOffset.UTC)).get(principal, null, null), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(rules, statistics);
    }

    @Test void criteriaSamplesOnlyAfterFreshFamilyLockEvenAcrossMidnight() {
        var clock = mock(Clock.class); var midnight = Instant.parse("2026-12-14T17:00:00Z");
        var active = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(30), midnight.plusSeconds(60));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenAnswer(call -> {
            when(clock.instant()).thenReturn(midnight); return Optional.of(active);
        });
        var response = service(clock).get(principal, null, AdminStatisticsPeriod.DAY);
        assertThat(response.generatedAt()).isEqualTo(midnight); assertThat(response.periodStart()).isEqualTo(midnight);
        assertThat(response.periodEnd()).isEqualTo(midnight.plusSeconds(86400));
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "backward"})
    void finalCheckRejectsExpiryAtExactBoundaryOrBackwardClockAfterQueryAndMapping(String changed) {
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, changed.equals("expiry") ? family.getExpiresAt() : family.getCreatedAt().minusNanos(1));
        error(() -> service(clock).get(principal, null, null), changed.equals("expiry") ? ErrorCode.UNAUTHENTICATED : ErrorCode.INTERNAL_ERROR);
        verify(statistics).aggregate(null, null, null);
    }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import org.mapstruct.factory.Mappers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.security.SecureRandom;
import java.util.Base64;
import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GuestUpgradeAuthenticationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T18:00:00Z");
    private static final String EMAIL = "new@example.test";
    private static final String PASSWORD = "Exact public password fixture";
    @Mock private AccountRepository accounts;
    @Mock private LoginIdentityRepository identities;
    @Mock private PlayerRepository players;
    @Mock private AuthSessionRepository families;
    @Mock private RefreshTokenRepository tokens;
    @Mock private RefreshTokenIssuanceService refresh;
    @Mock private AccessTokenService accessTokens;
    private final Player player = new Player("Guest profile", AvatarCode.AVATAR_02, NOW.minusSeconds(120));
    private final Account account = new Account(EMAIL, "fixture-hash", AccountRole.PLAYER, NOW);
    private AuthSession current = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(60), NOW.plusSeconds(3600));
    private final AuthSession other = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(3600));

    @BeforeEach
    void synchronization() { TransactionSynchronizationManager.initSynchronization(); }

    @AfterEach
    void clearSynchronization() { TransactionSynchronizationManager.clearSynchronization(); }

    @Test
    void ownedUpgradeRetiresAllGuestFamiliesAndFlushesLinkBeforeAccountIssuance() {
        other.revoke(NOW.minusSeconds(5));
        foundFamilies();
        var profile = upgradedPlayer();
        var credential = new RefreshTokenIssuanceService.IssuedRefreshToken("refresh-fixture", NOW.plusSeconds(604800));
        var access = new AccessTokenService.AccessToken("access-fixture", NOW.plusSeconds(900));
        when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(refresh.issueInitial(eq(player.getId()), any())).thenReturn(credential);
        when(accessTokens.issue(eq(player), any())).thenReturn(access);
        var result = upgrade(principal(), EMAIL, PASSWORD);
        var order = inOrder(identities, tokens, accounts, players, families, refresh, accessTokens);
        order.verify(identities).lockCurrentPlayer(player.getId());
        order.verify(tokens).findGuestFamilyIds(player.getId());
        order.verify(tokens).lockCurrentFamily(current.getId(), player.getId());
        order.verify(tokens).lockCurrentFamily(other.getId(), player.getId());
        order.verify(accounts).saveAndFlush(any());
        order.verify(players).flush();
        var saved = ArgumentCaptor.forClass(AuthSession.class);
        order.verify(families).saveAndFlush(saved.capture());
        var family = saved.getValue();
        order.verify(refresh).issueInitial(player.getId(), family.getId());
        order.verify(accessTokens).issue(player, family);
        assertThat(current.getRevokedAt()).isEqualTo(NOW);
        assertThat(other.getRevokedAt()).isEqualTo(NOW.minusSeconds(5));
        assertThat(player.getAccount()).isSameAs(account);
        assertThat(family.getPlayer().getId()).isEqualTo(player.getId());
        assertThat(family.getPrincipalType()).isEqualTo(PrincipalType.ACCOUNT);
        assertThat(family.getId().version()).isEqualTo(7);
        assertThat(family.getCreatedAt()).isEqualTo(NOW);
        assertThat(result.player()).isEqualTo(profile);
        assertThat(result.player().playerId()).isEqualTo(player.getId());
        assertThat(result.sessionExpiresAt()).isEqualTo(NOW.plusSeconds(604800));
        assertThat(result.accessToken()).isSameAs(access);
        assertThat(result.refresh()).isSameAs(credential);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "account"})
    void missingOrAccountPrincipalCannotEnterGuestUpgrade(String kind) {
        var principal = kind.equals("missing") ? null : new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT,
                account.getId(), current.getId(), AccountRole.PLAYER);
        assertError(() -> upgrade(principal, EMAIL, PASSWORD), kind.equals("missing") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(identities, tokens);
        assertNoAccountWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"player", "family", "wrong-kind", "foreign-session"})
    void missingOwnedDataAndUnboundCurrentFamilyCannotAuthorizeMutation(String missing) {
        if (!missing.equals("player")) {
            when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
            if (missing.equals("wrong-kind")) current = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            when(tokens.findGuestFamilyIds(player.getId())).thenReturn(List.of(current.getId()));
            if (!missing.equals("family")) when(tokens.lockCurrentFamily(current.getId(), player.getId())).thenReturn(Optional.of(current));
        }
        var principal = missing.equals("foreign-session")
                ? new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, UUID.fromString("019b0000-0000-7000-8000-000000000099"), AccountRole.PLAYER)
                : principal();
        assertError(() -> upgrade(principal, EMAIL, PASSWORD), ErrorCode.UNAUTHENTICATED);
        assertNoAccountWrites();
        assertThat(current.getRevokedAt()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"exact-expiry", "already-linked"})
    void currentExpiryOrChangedPlayerLinkCannotUseAnOldGuestPrincipal(String state) {
        if (state.equals("already-linked")) {
            player.linkAccount(account, NOW);
            when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        } else {
            current = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(60), NOW);
            foundFamilies();
        }
        assertError(() -> upgrade(principal(), EMAIL, PASSWORD), state.equals("already-linked") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED);
        assertNoAccountWrites();
        assertThat(current.getRevokedAt()).isNull();
    }

    @Test
    void backwardClockCannotPartiallyRetireAFutureCreatedGuestFamily() {
        var future = new AuthSession(player, PrincipalType.GUEST, NOW.plusSeconds(1), NOW.plusSeconds(3600));
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(tokens.findGuestFamilyIds(player.getId())).thenReturn(List.of(current.getId(), future.getId()));
        when(tokens.lockCurrentFamily(current.getId(), player.getId())).thenReturn(Optional.of(current));
        when(tokens.lockCurrentFamily(future.getId(), player.getId())).thenReturn(Optional.of(future));
        assertError(() -> upgrade(principal(), EMAIL, PASSWORD), ErrorCode.UNAUTHENTICATED);
        assertNoAccountWrites();
        assertThat(current.getRevokedAt()).isNull();
        assertThat(future.getRevokedAt()).isNull();
    }

    @Test
    void rejectedEmailDoesNotRetireAnyGuestFamily() {
        foundFamilies();
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(account));
        assertError(() -> upgrade(principal(), EMAIL, PASSWORD), ErrorCode.REGISTRATION_CONFLICT);
        assertThat(current.getRevokedAt()).isNull();
        assertThat(other.getRevokedAt()).isNull();
        verifyNoInteractions(players, families, refresh, accessTokens);
    }

    @Test
    void initialCredentialFailureCannotReturnPartialUpgradeOrSignAccess() {
        foundFamilies();
        upgradedPlayer();
        when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(refresh.issueInitial(eq(player.getId()), any())).thenThrow(failure);
        assertThatThrownBy(() -> upgrade(principal(), EMAIL, PASSWORD)).isSameAs(failure);
        verifyNoInteractions(accessTokens); // Real rollback is verified by H2 HTTP checks.
    }

    private void foundFamilies() {
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(tokens.findGuestFamilyIds(player.getId())).thenReturn(List.of(current.getId(), other.getId()));
        when(tokens.lockCurrentFamily(current.getId(), player.getId())).thenReturn(Optional.of(current));
        when(tokens.lockCurrentFamily(other.getId(), player.getId())).thenReturn(Optional.of(other));
    }

    private PlayerProfileResponse upgradedPlayer() {
        var profile = new PlayerProfileResponse(player.getId(), player.getNickname(), player.getAvatarCode(), player.getCreatedAt(), NOW);
        when(accounts.saveAndFlush(any())).thenReturn(account);
        return profile;
    }

    private PlayerPrincipal principal() { return new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, current.getId(), AccountRole.PLAYER); }

    private void assertNoAccountWrites() { verify(accounts, never()).saveAndFlush(any()); verifyNoInteractions(players, families, refresh, accessTokens); }

    private void assertError(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code)).hasMessage(code.getMessage());
    }

    private SignupCompletionService.RegisteredAccount upgrade(PlayerPrincipal principal, String email, String password) {
        var service = new SignupCompletionService(accounts, players, identities, tokens, families, refresh, accessTokens,
                Mappers.getMapper(PlayerMapper.class), new RefreshCredentialService(new SecureRandom()),
                new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), Clock.fixed(NOW, ZoneOffset.UTC));
        var profile = service.guestProfile(principal);
        var pending = new PendingSignupService.Pending(UuidCreator.getTimeOrderedEpoch(NOW), email, "fixture-hash",
                profile.nickname(), profile.avatarCode(), principal.playerId(), principal.authSessionId(),
                NOW.minusSeconds(60), NOW.plusSeconds(240), NOW, "encrypted-otp-fixture");
        var cookie = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        return service.complete(new PendingSignupService.Claim(cookie, pending, cookie), principal, new SignupCompletionService.Outcome());
    }
}

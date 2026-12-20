package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class SignupCompletionServiceTest {
    @Mock private AccountRepository accounts;
    @Mock private PlayerRepository players;
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository tokens;
    @Mock private AuthSessionRepository families;
    @Mock private RefreshTokenIssuanceService refresh;
    @Mock private AccessTokenService access;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final RefreshCredentialService secrets = new RefreshCredentialService(new SecureRandom());
    private final String cookie = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
    private SignupCompletionService service;

    @BeforeEach void setup() {
        // Thread-local synchronization only, no application context/transaction manager/database.
        TransactionSynchronizationManager.initSynchronization();
        service = new SignupCompletionService(accounts, players, identities, tokens, families, refresh, access,
                Mappers.getMapper(PlayerMapper.class), secrets, new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), Clock.fixed(now, ZoneOffset.UTC));
    }
    @AfterEach void cleanup() { TransactionSynchronizationManager.clearSynchronization(); }
    private PendingSignupService.Claim claim(PlayerPrincipal guest, boolean expired) {
        var data = new PendingSignupService.Pending(com.github.f4b6a3.uuid.UuidCreator.getTimeOrderedEpoch(now), "new@example.test", "frozen-hash",
                "Pending name", AvatarCode.AVATAR_01, guest == null ? null : guest.playerId(), guest == null ? null : guest.authSessionId(),
                now.minusSeconds(60), expired ? now : now.plusSeconds(240), now, "ciphertext");
        return new PendingSignupService.Claim(cookie, data, cookie);
    }
    private void saves() {
        when(accounts.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(refresh.issueInitial(any(), any())).thenReturn(new RefreshTokenIssuanceService.IssuedRefreshToken("refresh-fixture", now.plusSeconds(604800)));
        when(access.issue(any(), any())).thenReturn(new AccessTokenService.AccessToken("access-fixture", now.plusSeconds(900)));
    }

    @Test void newSignupPersistsFrozenHashVerifiedReceiptAndLinkedPlayerBeforeIssuingCredentials() {
        saves(); when(players.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var claim = claim(null, false);
        var result = service.complete(claim, null, new SignupCompletionService.Outcome());
        var saved = ArgumentCaptor.forClass(Account.class); verify(accounts).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getPasswordHash()).isEqualTo("frozen-hash");
        assertThat(saved.getValue().getSignupId()).isEqualTo(claim.pending().signupId());
        assertThat(saved.getValue().getSignupOwnerHash()).isEqualTo(secrets.hash(cookie));
        assertThat(saved.getValue().getEmailVerifiedAt()).isEqualTo(now);
        assertThat(result.player().nickname()).isEqualTo("Pending name");
        assertThat(result.accessToken().value()).isEqualTo("access-fixture");
        var family = ArgumentCaptor.forClass(AuthSession.class);
        verify(families).saveAndFlush(family.capture());
        assertThat(result.authSessionId()).isEqualTo(family.getValue().getId());
        assertThat(result.sessionExpiresAt()).isEqualTo(now.plusSeconds(604800));
        assertThat(result.refresh().credential()).isEqualTo("refresh-fixture");
        assertThat(result.refresh().expiresAt()).isEqualTo(now.plusSeconds(604800));
        assertThat(result.toString()).contains("[REDACTED]")
                .doesNotContain("access-fixture", "refresh-fixture", "frozen-hash", cookie);
    }

    @Test void upgradePreservesCurrentGuestProfileAndRetiresAllOwnedGuestFamilies() {
        var player = new Player("Current guest", AvatarCode.AVATAR_03, now.minusSeconds(120));
        var current = new AuthSession(player, PrincipalType.GUEST, now.minusSeconds(100), now.plusSeconds(600));
        var expired = new AuthSession(player, PrincipalType.GUEST, now.minusSeconds(100), now.minusSeconds(1));
        var principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, current.getId(), AccountRole.PLAYER);
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(tokens.findGuestFamilyIds(player.getId())).thenReturn(List.of(expired.getId(), current.getId()));
        when(tokens.lockCurrentFamily(current.getId(), player.getId())).thenReturn(Optional.of(current));
        when(tokens.lockCurrentFamily(expired.getId(), player.getId())).thenReturn(Optional.of(expired));
        saves();
        var result = service.complete(claim(principal, false), principal, new SignupCompletionService.Outcome());
        assertThat(result.player().playerId()).isEqualTo(player.getId());
        assertThat(result.player().nickname()).isEqualTo("Current guest");
        assertThat(result.player().avatarCode()).isEqualTo(AvatarCode.AVATAR_03);
        assertThat(current.getRevokedAt()).isEqualTo(now); assertThat(expired.getRevokedAt()).isEqualTo(now);
        assertThat(player.getAccount().getEmailVerifiedAt()).isEqualTo(now);
    }

    @Test void exactExpiryDeniesCompletionBeforeAnyDatabaseWrite() {
        assertThatThrownBy(() -> service.complete(claim(null, true), null, new SignupCompletionService.Outcome()))
                .isInstanceOf(AppException.class).satisfies(e -> assertThat(((AppException)e).getErrorCode()).isEqualTo(ErrorCode.INVALID_SIGNUP_SESSION));
        verifyNoInteractions(accounts, players, identities, tokens, families, refresh, access);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void receiptReadRequiresMatchingOwnerBeforeReportingCompleted(boolean sameOwner) {
        var claim = claim(null, false);
        var account = new Account(claim.pending().email(), "frozen-hash", AccountRole.PLAYER, now);
        account.recordVerifiedSignup(claim.pending().signupId(), sameOwner ? secrets.hash(cookie) : "f".repeat(64), now);
        when(accounts.findBySignupId(claim.pending().signupId())).thenReturn(Optional.of(account));
        if (sameOwner) assertThat(service.isCompleted(claim, null)).isTrue();
        else assertThatThrownBy(() -> service.isCompleted(claim, null)).isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException)e).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(account.getPasswordHash()).isEqualTo("frozen-hash"); verifyNoInteractions(families, refresh, access);
    }

    @Test void uncommittedReceiptIsReportedAsInProgressWithoutMintingCredentials() {
        assertThat(service.isCompleted(claim(null, false), null)).isFalse();
        verifyNoInteractions(players, identities, tokens, families, refresh, access);
    }
}

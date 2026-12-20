package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.AuthProperties;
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
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Preserves the three former registration-auth scenarios against OTP completion. */
@ExtendWith(MockitoExtension.class)
class RegistrationAuthenticationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T17:00:00Z");
    private static final String EMAIL = "new@example.test";
    @Mock private AccountRepository accounts;
    @Mock private PlayerRepository players;
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository tokens;
    @Mock private AuthSessionRepository families;
    @Mock private RefreshTokenIssuanceService refresh;
    @Mock private AccessTokenService accessTokens;
    private SignupCompletionService service;

    @BeforeEach
    void setup() {
        // Synchronization only: unit tests do not start Spring or a database transaction.
        TransactionSynchronizationManager.initSynchronization();
        service = new SignupCompletionService(accounts, players, identities, tokens, families, refresh,
                accessTokens, Mappers.getMapper(PlayerMapper.class), new RefreshCredentialService(new SecureRandom()),
                new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void cleanup() { TransactionSynchronizationManager.clearSynchronization(); }

    @Test
    void persistsLinkBeforeInitialLocksAndReturnsOneClockBoundAccountFamilyAndCredentials() {
        savedRegistration();
        var access = new AccessTokenService.AccessToken("access-fixture", NOW.plusSeconds(900));
        var credential = new RefreshTokenIssuanceService.IssuedRefreshToken("refresh-fixture", NOW.plusSeconds(604800));
        when(refresh.issueInitial(any(), any())).thenReturn(credential);
        when(accessTokens.issue(any(), any())).thenReturn(access);
        var result = service.complete(claim(), null, new SignupCompletionService.Outcome());
        var order = inOrder(accounts, players, families, refresh, accessTokens);
        var savedAccount = ArgumentCaptor.forClass(Account.class);
        var savedPlayer = ArgumentCaptor.forClass(Player.class);
        var savedFamily = ArgumentCaptor.forClass(AuthSession.class);
        order.verify(accounts).saveAndFlush(savedAccount.capture());
        order.verify(players).saveAndFlush(savedPlayer.capture());
        order.verify(families).saveAndFlush(savedFamily.capture());
        var player = savedPlayer.getValue();
        var family = savedFamily.getValue();
        order.verify(refresh).issueInitial(player.getId(), family.getId());
        order.verify(accessTokens).issue(player, family);
        assertThat(player.getAccount()).isSameAs(savedAccount.getValue());
        assertThat(savedAccount.getValue().getPasswordHash()).isEqualTo("frozen-password-hash");
        assertThat(savedAccount.getValue().getEmailVerifiedAt()).isEqualTo(NOW);
        assertThat(family.getPrincipalType()).isEqualTo(PrincipalType.ACCOUNT);
        assertThat(family.getCreatedAt()).isEqualTo(NOW);
        assertThat(family.getId().version()).isEqualTo(7);
        assertThat(family.getExpiresAt()).isEqualTo(NOW.plusSeconds(604800));
        assertThat(result.player().playerId()).isEqualTo(player.getId());
        assertThat(result.player().nickname()).isEqualTo("New player");
        assertThat(result.authSessionId()).isEqualTo(family.getId());
        assertThat(result.sessionExpiresAt()).isEqualTo(family.getExpiresAt());
        assertThat(result.accessToken()).isSameAs(access);
        assertThat(result.refresh()).isSameAs(credential);
        assertThat(result.toString()).contains("[REDACTED]")
                .doesNotContain("frozen-password-hash", access.value(), credential.credential());
    }

    @Test
    void rejectedRegistrationCannotCreateAuthenticationState() {
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(new Account(EMAIL, "existing-hash", AccountRole.PLAYER, NOW)));
        assertThatThrownBy(() -> service.complete(claim(), null, new SignupCompletionService.Outcome()))
                .isInstanceOf(AppException.class)
                .satisfies(error -> assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.REGISTRATION_CONFLICT));
        verify(accounts, never()).saveAndFlush(any());
        verifyNoInteractions(players, families, refresh, accessTokens);
    }

    @Test
    void initialCredentialFailureCannotReturnPartialAuthenticationOrSignAccess() {
        savedRegistration();
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(refresh.issueInitial(any(), any())).thenThrow(failure);
        assertThatThrownBy(() -> service.complete(claim(), null, new SignupCompletionService.Outcome())).isSameAs(failure);
        verifyNoInteractions(accessTokens);
    }

    private void savedRegistration() {
        when(accounts.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(players.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    }

    private PendingSignupService.Claim claim() {
        var pending = new PendingSignupService.Pending(UuidCreator.getTimeOrderedEpoch(NOW), EMAIL, "frozen-password-hash",
                "New player", AvatarCode.AVATAR_01, null, null, NOW.minusSeconds(60), NOW.plusSeconds(240), NOW, "encrypted-otp");
        return new PendingSignupService.Claim(Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),
                pending, "claim-fixture");
    }
}

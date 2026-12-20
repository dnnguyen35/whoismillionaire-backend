package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LoginServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00.123456Z");
    private static final String EMAIL = "player@example.test";
    private static final String PASSWORD = " Exact mật khẩu ";
    private static final String HASH = "current-password-hash";
    @Mock private LoginIdentityRepository identities;
    @Mock private AuthSessionRepository sessions;
    @Mock private LoginCredentialVerifier verifier;
    @Mock private AccessTokenService tokens;
    @Spy private PlayerMapper mapper = Mappers.getMapper(PlayerMapper.class);
    private final Account account = new Account(EMAIL, HASH, AccountRole.ADMIN, NOW.minusSeconds(60));
    private final Player player = new Player("Player", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final AuthProperties auth = new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7));
    private final AccessTokenService.AccessToken token = new AccessTokenService.AccessToken("unit-token", NOW.plusSeconds(900));
    private LoginService service;

    @BeforeEach
    void setUp() {
        player.linkAccount(account, NOW.minusSeconds(30));
        service = new LoginService(identities, sessions, new CredentialValidator(), verifier, tokens,
                mapper, auth, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void loginNormalizesEmailMatchesExactPasswordAndFlushesFamilyBeforeSigning() {
        foundAccount();
        when(verifier.matches(PASSWORD, HASH)).thenReturn(true);
        when(tokens.issue(any(), any())).thenReturn(token);

        var result = service.login(" Player@EXAMPLE.TEST ", PASSWORD);

        var captured = ArgumentCaptor.forClass(AuthSession.class);
        var order = inOrder(verifier, identities, sessions, tokens, mapper);
        order.verify(verifier).validateInput(PASSWORD);
        order.verify(identities).findPlayerIdByEmail(EMAIL);
        order.verify(identities).lockCurrentPlayer(player.getId());
        order.verify(identities).lockCurrentAccount(account.getId());
        order.verify(verifier).matches(PASSWORD, HASH);
        order.verify(sessions).saveAndFlush(captured.capture());
        AuthSession family = captured.getValue();
        order.verify(tokens).issue(player, family);
        order.verify(mapper).toResponse(player);
        assertThat(family.getId().version()).isEqualTo(7);
        assertThat(family.getPlayer()).isSameAs(player);
        assertThat(family.getPrincipalType()).isEqualTo(PrincipalType.ACCOUNT);
        assertThat(family.getCreatedAt()).isEqualTo(NOW);
        assertThat(family.getExpiresAt()).isEqualTo(NOW.plus(auth.familyLifetime()));
        assertThat(family.getRevokedAt()).isNull();
        assertThat(result.authSessionId()).isEqualTo(family.getId());
        assertThat(result.sessionExpiresAt()).isEqualTo(family.getExpiresAt());
        assertThat(result.player().playerId()).isEqualTo(player.getId());
        assertThat(result.player().nickname()).isEqualTo(player.getNickname());
        assertThat(result.accessToken()).isSameAs(token);
        assertThat(result.toString()).doesNotContain("unit-token", HASH, PASSWORD);
        assertThat(account.getRole()).isEqualTo(AccountRole.ADMIN);
        assertThat(account.getPasswordHash()).isEqualTo(HASH);
        assertThat(player.getUpdatedAt()).isEqualTo(NOW.minusSeconds(30));
    }

    @Test
    void missingIdentityUsesDummyAndReturnsSameSafeCredentialsError() {
        assertDenied();
        verify(verifier).matches(PASSWORD, null);
        verifyNoInteractions(sessions, tokens, mapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {"player", "link", "account", "email"})
    void missingOrChangedIdentityUnderLockIsDeniedWithoutWrites(String missing) {
        when(identities.findPlayerIdByEmail(EMAIL)).thenReturn(Optional.of(player.getId()));
        if (!missing.equals("player")) {
            when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
            if (missing.equals("link")) {
                ReflectionTestUtils.setField(player, "account", null);
            } else if (missing.equals("email")) {
                when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
                ReflectionTestUtils.setField(account, "email", "changed@example.test");
            }
        }
        assertDenied();
        verify(verifier).matches(PASSWORD, null);
        verifyNoInteractions(sessions, tokens, mapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-password", "locked-account"})
    void wrongOrLockedCredentialsAreMatchedAndDeniedWithoutWrites(String reason) {
        foundAccount();
        if (reason.equals("locked-account")) {
            ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
            when(verifier.matches(PASSWORD, HASH)).thenReturn(true);
        }
        assertDenied();
        verify(verifier).matches(PASSWORD, HASH);
        verifyNoInteractions(sessions, tokens, mapper);
        assertThat(account.getRevision()).isZero();
        assertThat(player.getRevision()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"email", "password"})
    void invalidInputIsRejectedBeforeDiscoveryOrWrites(String field) {
        String email = field.equals("email") ? "invalid-email" : EMAIL;
        String password = field.equals("password") ? null : PASSWORD;
        if (field.equals("password")) {
            doThrow(new AppException(ErrorCode.VALIDATION_ERROR)).when(verifier).validateInput(null);
        }
        AppException error = catchThrowableOfType(AppException.class, () -> service.login(email, password));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(identities, sessions, tokens, mapper);
    }

    @Test
    void corruptHashFailurePropagatesBeforeCreatingSession() {
        foundAccount();
        when(verifier.matches(PASSWORD, HASH)).thenThrow(new AppException(ErrorCode.INTERNAL_ERROR));
        AppException error = catchThrowableOfType(AppException.class, () -> service.login(EMAIL, PASSWORD));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(sessions, tokens, mapper);
    }

    @Test
    void lockFailurePropagatesWithoutCreatingSession() {
        when(identities.findPlayerIdByEmail(EMAIL)).thenReturn(Optional.of(player.getId()));
        var failure = new PessimisticLockingFailureException("unit-lock-failure");
        when(identities.lockCurrentPlayer(player.getId())).thenThrow(failure);
        assertThatThrownBy(() -> service.login(EMAIL, PASSWORD)).isSameAs(failure);
        verifyNoInteractions(sessions, tokens, mapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {"storage", "signing", "mapping"})
    void failuresAfterAuthenticationPropagateToTransactionBoundary(String stage) {
        foundAccount();
        when(verifier.matches(PASSWORD, HASH)).thenReturn(true);
        var failure = new IllegalStateException("unit-" + stage + "-failure");
        switch (stage) {
            case "storage" -> when(sessions.saveAndFlush(any())).thenThrow(failure);
            case "signing" -> when(tokens.issue(any(), any())).thenThrow(failure);
            case "mapping" -> {
                when(tokens.issue(any(), any())).thenReturn(token);
                doThrow(failure).when(mapper).toResponse(player);
            }
            default -> throw new IllegalArgumentException(stage);
        }
        assertThatThrownBy(() -> service.login(EMAIL, PASSWORD)).isSameAs(failure);
        if (stage.equals("storage")) verifyNoInteractions(tokens, mapper);
        if (stage.equals("signing")) verifyNoInteractions(mapper);
    }

    private void foundAccount() {
        when(identities.findPlayerIdByEmail(EMAIL)).thenReturn(Optional.of(player.getId()));
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
    }

    private void assertDenied() {
        AppException error = catchThrowableOfType(AppException.class, () -> service.login(EMAIL, PASSWORD));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
        assertThat(error.getStatus().value()).isEqualTo(401);
        assertThat(error).hasMessage("Invalid email or password").hasNoCause();
        assertThat(error.getDetails()).isEmpty();
    }
}

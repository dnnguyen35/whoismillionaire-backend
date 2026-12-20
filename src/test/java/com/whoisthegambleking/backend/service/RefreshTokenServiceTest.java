package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T13:00:00.123456Z");
    // Deterministic public fixtures. Credential encoding/hash correctness is covered by F14.4.
    private static final String OLD = "old-credential-fixture";
    private static final String NEXT = "next-credential-fixture";
    private static final String HASH = "a".repeat(64);
    private static final String NEXT_HASH = "b".repeat(64);
    private static final AccessTokenService.AccessToken ACCESS =
            new AccessTokenService.AccessToken("access-fixture", NOW.plusSeconds(900));
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository tokens;
    @Mock private RefreshCredentialService credentials;
    @Mock private AccessTokenService accessTokens;
    private final Player player = new Player("Refresh player", AvatarCode.AVATAR_01, NOW.minusSeconds(120));
    private final Account account = new Account("rotate@example.test", "fixture-hash", AccountRole.ADMIN, NOW.minusSeconds(120));
    private AuthSession family;
    private RefreshToken token;
    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(60), NOW.plusSeconds(604800));
        token = new RefreshToken(family, 4, HASH, NOW.minusSeconds(30));
        service = new RefreshTokenService(identities, tokens, credentials, accessTokens, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @EnumSource(PrincipalType.class)
    void rotatesGuestOrAccountWithCurrentLockedIdentityAndAbsoluteFamilyExpiry(PrincipalType kind) {
        if (kind == PrincipalType.ACCOUNT) linkAccount();
        foundToken();
        canIssue();
        var result = service.rotate(OLD).orElseThrow();

        var order = inOrder(tokens, identities, accessTokens);
        order.verify(tokens).findIdentityByHash(HASH);
        order.verify(identities).lockCurrentPlayer(player.getId());
        if (kind == PrincipalType.ACCOUNT) order.verify(identities).lockCurrentAccount(account.getId());
        order.verify(tokens).lockCurrentFamily(family.getId(), player.getId());
        order.verify(tokens).lockCurrentToken(token.getId(), family.getId());
        order.verify(accessTokens).issue(player, family);
        var captured = ArgumentCaptor.forClass(RefreshToken.class);
        order.verify(tokens).saveAndFlush(captured.capture());
        var successor = captured.getValue();
        assertThat(token.getUsedAt()).isEqualTo(NOW);
        assertThat(token.getCredentialHash()).isEqualTo(HASH);
        assertThat(successor.getFamily()).isSameAs(family);
        assertThat(successor.getGeneration()).isEqualTo(5);
        assertThat(successor.getCredentialHash()).isEqualTo(NEXT_HASH);
        assertThat(successor.getCreatedAt()).isEqualTo(NOW);
        assertThat(successor.getUsedAt()).isNull();
        assertThat(successor.getId().version()).isEqualTo(7);
        assertThat(family.getRevokedAt()).isNull();
        assertThat(result.refreshCredential()).isEqualTo(NEXT);
        assertThat(result.refreshExpiresAt()).isEqualTo(family.getExpiresAt());
        assertThat(result.accessToken()).isSameAs(ACCESS);
        assertThat(result.toString()).contains("[REDACTED]").doesNotContain(OLD, NEXT, ACCESS.value());
    }

    @Test
    void malformedCredentialIsDeniedBeforeDiscovery() {
        when(credentials.hash(OLD)).thenThrow(new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        assertThat(service.rotate(OLD)).isEmpty();
        verifyNoInteractions(tokens, identities, accessTokens);
    }

    @Test
    void hashInfrastructureFailureIsNotTreatedAsInvalidCredential() {
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(credentials.hash(OLD)).thenThrow(failure);
        assertThatThrownBy(() -> service.rotate(OLD)).isSameAs(failure);
        verifyNoInteractions(tokens, identities, accessTokens);
    }

    @Test
    void unknownHashIsDeniedWithoutIdentityLocks() {
        discover();
        assertThat(service.rotate(OLD)).isEmpty();
        verifyNoInteractions(identities, accessTokens);
        assertNoRotation();
    }

    @ParameterizedTest
    @ValueSource(strings = {"player", "account", "family", "token"})
    void missingCurrentOwnedDataIsDeniedWithoutIssuingOrWriting(String missing) {
        if (missing.equals("account")) linkAccount();
        discoverIdentity();
        if (!missing.equals("player")) {
            when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        }
        if (missing.equals("token")) {
            when(tokens.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        }
        assertThat(service.rotate(OLD)).isEmpty();
        assertNoRotation();
    }

    @Test
    void changedAccountLinkAfterDiscoveryIsDenied() {
        discoverIdentity(); // Discovery saw a guest; the locked current player was upgraded.
        player.linkAccount(account, NOW.minusSeconds(10));
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
        assertThat(service.rotate(OLD)).isEmpty();
        verify(tokens, never()).lockCurrentFamily(any(), any());
        assertNoRotation();
    }

    @ParameterizedTest
    @ValueSource(strings = {"exact-expiry", "revoked", "guest-linked", "account-unlinked", "locked-account", "future-token", "hash-mismatch"})
    void ineligibleCurrentStateDoesNotConsumeToken(String state) {
        switch (state) {
            case "exact-expiry" -> family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(60), NOW);
            case "revoked" -> family.revoke(NOW.minusSeconds(5));
            case "guest-linked" -> player.linkAccount(account, NOW.minusSeconds(10));
            case "account-unlinked" -> family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            case "locked-account" -> {
                linkAccount();
                ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
            }
            case "future-token", "hash-mismatch" -> { }
            default -> throw new IllegalArgumentException(state);
        }
        token = new RefreshToken(family, 4, state.equals("hash-mismatch") ? NEXT_HASH : HASH,
                state.equals("future-token") ? NOW.plusSeconds(1) : NOW.minusSeconds(30));
        foundToken();
        Instant revokedBefore = family.getRevokedAt();
        assertThat(service.rotate(OLD)).isEmpty();
        assertThat(family.getRevokedAt()).isEqualTo(revokedBefore);
        assertNoRotation();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void knownUsedCredentialReturnsDenialWithFamilyRevokedEvenWhenAccountLocked(boolean lockedAccount) {
        if (lockedAccount) {
            linkAccount();
            ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
        }
        token.markUsed(NOW.minusSeconds(5));
        foundToken();
        assertThat(service.rotate(OLD)).isEmpty(); // No exception that would roll back revocation.
        assertThat(family.getRevokedAt()).isEqualTo(NOW);
        assertThat(token.getUsedAt()).isEqualTo(NOW.minusSeconds(5));
        verify(tokens, never()).saveAndFlush(any());
        verify(credentials, never()).generate();
        verifyNoInteractions(accessTokens);
    }

    @Test
    void generationOverflowIsSafeInternalFailureBeforeAnyWrite() {
        token = new RefreshToken(family, Long.MAX_VALUE, HASH, NOW.minusSeconds(30));
        foundToken();
        assertThatThrownBy(() -> service.rotate(OLD)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR))
                .hasMessage(ErrorCode.INTERNAL_ERROR.getMessage()).hasNoCause();
        assertNoRotation();
    }

    @Test
    void accessExpiryDenialDoesNotConsumeCredential() {
        foundToken();
        when(accessTokens.issue(player, family)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        assertThat(service.rotate(OLD)).isEmpty();
        assertUnchanged();
        verify(credentials, never()).generate();
    }

    @Test
    void signingFailurePropagatesWithoutCredentialWrites() {
        foundToken();
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(accessTokens.issue(player, family)).thenThrow(failure);
        assertThatThrownBy(() -> service.rotate(OLD)).isSameAs(failure);
        assertUnchanged();
        verify(credentials, never()).generate();
    }

    @Test
    void secretGenerationFailurePropagatesWithoutConsumingToken() {
        foundToken();
        when(accessTokens.issue(player, family)).thenReturn(ACCESS);
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(credentials.generate()).thenThrow(failure);
        assertThatThrownBy(() -> service.rotate(OLD)).isSameAs(failure);
        assertUnchanged();
    }

    @Test
    void persistenceFailurePropagatesToRollBackTransactionInsteadOfReturningDenial() {
        foundToken();
        canIssue();
        var failure = new DataIntegrityViolationException("fixture-storage-failure");
        when(tokens.saveAndFlush(any())).thenThrow(failure);
        assertThatThrownBy(() -> service.rotate(OLD)).isSameAs(failure);
        assertThat(token.getUsedAt()).isEqualTo(NOW); // Managed mutation; real rollback is F14.6.
        assertThat(family.getRevokedAt()).isNull();
    }

    private void discover() {
        when(credentials.hash(OLD)).thenReturn(HASH);
    }

    private void discoverIdentity() {
        discover();
        when(tokens.findIdentityByHash(HASH)).thenReturn(Optional.of(new RefreshTokenRepository.Identity(
                token.getId(), family.getId(), player.getId(), player.getAccount() == null ? null : player.getAccount().getId())));
    }

    private void foundToken() {
        discoverIdentity();
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        if (player.getAccount() != null) {
            when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
        }
        when(tokens.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(tokens.lockCurrentToken(token.getId(), family.getId())).thenReturn(Optional.of(token));
    }

    private void linkAccount() {
        player.linkAccount(account, NOW.minusSeconds(10));
        family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(604800));
        token = new RefreshToken(family, 4, HASH, NOW.minusSeconds(30));
    }

    private void canIssue() {
        when(accessTokens.issue(player, family)).thenReturn(ACCESS);
        when(credentials.generate()).thenReturn(NEXT);
        when(credentials.hash(NEXT)).thenReturn(NEXT_HASH);
    }

    private void assertNoRotation() {
        assertUnchanged();
        verify(credentials, never()).generate();
        verifyNoInteractions(accessTokens);
    }

    private void assertUnchanged() {
        assertThat(token.getUsedAt()).isNull();
        verify(tokens, never()).saveAndFlush(any());
    }
}

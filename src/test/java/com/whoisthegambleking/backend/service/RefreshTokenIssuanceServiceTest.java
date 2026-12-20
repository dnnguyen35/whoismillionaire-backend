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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenIssuanceServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T13:00:00.123456Z");
    // Public fixture: bytes 0..31, not application credentials.
    private static final String CREDENTIAL = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";
    private static final String HASH = "ea866a757e4c38babfa8127cbe9a409d3e1f93a00ff1488ff735fcf917afffd0";
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository tokens;
    private final ControlledRandom random = new ControlledRandom();
    private final Player player = new Player("Refresh player", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final Account account = new Account("refresh@example.test", "fixture-hash", AccountRole.PLAYER, NOW.minusSeconds(60));
    private AuthSession family;
    private RefreshCredentialService credentials;
    private RefreshTokenIssuanceService service;

    @BeforeEach
    void setUp() {
        family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(60), NOW.plusSeconds(7 * 86400));
        credentials = new RefreshCredentialService(random);
        service = new RefreshTokenIssuanceService(identities, tokens, credentials, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @EnumSource(PrincipalType.class)
    void issuesOneHashOnlyGenerationZeroForEligibleGuestOrAccount(PrincipalType kind) {
        if (kind == PrincipalType.ACCOUNT) linkAccount();
        foundFamily();
        deterministicRandom();
        var result = service.issueInitial(player.getId(), family.getId());

        var order = inOrder(identities, tokens);
        order.verify(identities).lockCurrentPlayer(player.getId());
        if (kind == PrincipalType.ACCOUNT) order.verify(identities).lockCurrentAccount(account.getId());
        order.verify(tokens).lockCurrentFamily(family.getId(), player.getId());
        order.verify(tokens).hasTokensForFamily(family.getId());
        assertThat(random.calls).isEqualTo(1);
        var captured = ArgumentCaptor.forClass(RefreshToken.class);
        order.verify(tokens).saveAndFlush(captured.capture());
        var stored = captured.getValue();
        assertThat(stored.getFamily()).isSameAs(family);
        assertThat(stored.getGeneration()).isZero();
        assertThat(stored.getCredentialHash()).isEqualTo(HASH).isNotEqualTo(CREDENTIAL);
        assertThat(stored.getCreatedAt()).isEqualTo(NOW);
        assertThat(stored.getId().version()).isEqualTo(7);
        assertThat(stored.getUsedAt()).isNull();
        assertThat(result.credential()).isEqualTo(CREDENTIAL).hasSize(43).doesNotContain("=", "+", "/");
        assertThat(result.expiresAt()).isEqualTo(family.getExpiresAt());
        assertThat(result.toString()).contains("[REDACTED]").doesNotContain(CREDENTIAL);
        assertThat(family.getRevokedAt()).isNull();
        assertThat(family.getRevision()).isZero();
    }

    @Test
    void missingTrustedIdIsRejectedBeforeAnyLookup() {
        assertError(() -> service.issueInitial(null, family.getId()), ErrorCode.INVALID_REFRESH_TOKEN);
        verifyNoInteractions(identities, tokens);
        assertThat(random.calls).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"player", "account", "family"})
    void missingOwnedDataCannotGenerateOrPersistCredential(String missing) {
        if (!missing.equals("player")) {
            when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
            if (missing.equals("account")) player.linkAccount(account, NOW.minusSeconds(30));
        }
        assertError(() -> service.issueInitial(player.getId(), family.getId()), ErrorCode.INVALID_REFRESH_TOKEN);
        assertNoCredentialWrite();
    }

    @ParameterizedTest
    @ValueSource(strings = {"exact-expiry", "revoked", "guest-linked", "account-unlinked", "locked-account"})
    void ineligibleFamilyIsDeniedBeforeGeneratingSecret(String state) {
        switch (state) {
            case "exact-expiry" -> family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(60), NOW);
            case "revoked" -> family.revoke(NOW);
            case "guest-linked" -> {
                player.linkAccount(account, NOW.minusSeconds(30));
                when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
            }
            case "account-unlinked" -> family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            case "locked-account" -> {
                linkAccount();
                ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
            }
            default -> throw new IllegalArgumentException(state);
        }
        foundFamily();
        assertError(() -> service.issueInitial(player.getId(), family.getId()), ErrorCode.INVALID_REFRESH_TOKEN);
        assertNoCredentialWrite();
    }

    @Test
    void existingFamilyCredentialCannotBeIssuedAgain() {
        foundFamily();
        when(tokens.hasTokensForFamily(family.getId())).thenReturn(true);
        assertError(() -> service.issueInitial(player.getId(), family.getId()), ErrorCode.REFRESH_ALREADY_ISSUED);
        assertNoCredentialWrite();
    }

    @Test
    void storageFailurePropagatesToCallerTransactionWithoutReturningSecret() {
        foundFamily();
        deterministicRandom();
        var failure = new DataIntegrityViolationException("fixture-storage-failure");
        when(tokens.saveAndFlush(any())).thenThrow(failure);
        assertThatThrownBy(() -> service.issueInitial(player.getId(), family.getId())).isSameAs(failure);
        assertThat(family.getRevokedAt()).isNull();
    }

    @Test
    void randomProviderFailureReturnsSafeErrorWithoutWriting() {
        foundFamily();
        random.enabled = true;
        random.fail = true;
        assertError(() -> service.issueInitial(player.getId(), family.getId()), ErrorCode.INTERNAL_ERROR);
        verify(tokens, never()).saveAndFlush(any());
    }

    static Stream<String> malformedCredentials() {
        return Arrays.asList(null, "a".repeat(44), "!".repeat(43), CREDENTIAL.substring(0, 42) + "9").stream();
    }

    @ParameterizedTest
    @MethodSource("malformedCredentials")
    void hashingRejectsMissingOversizedInvalidAlphabetAndNoncanonicalPadBits(String input) {
        assertError(() -> credentials.hash(input), ErrorCode.INVALID_REFRESH_TOKEN);
        verifyNoInteractions(identities, tokens);
        assertThat(random.calls).isZero();
    }

    private void foundFamily() {
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(tokens.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
    }

    private void linkAccount() {
        player.linkAccount(account, NOW.minusSeconds(30));
        family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(7 * 86400));
        when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
    }

    private void deterministicRandom() {
        random.enabled = true;
    }

    private static class ControlledRandom extends SecureRandom {
        private boolean enabled;
        private boolean fail;
        private int calls;

        @Override
        public void nextBytes(byte[] bytes) {
            assertThat(enabled).as("secret generation allowed only after eligibility checks").isTrue();
            calls++;
            if (fail) throw new IllegalStateException("private-provider-details");
            assertThat(bytes).hasSize(32);
            for (int index = 0; index < bytes.length; index++) bytes[index] = (byte) index;
        }
    }

    private void assertNoCredentialWrite() {
        assertThat(random.calls).isZero();
        verify(tokens, never()).saveAndFlush(any());
    }

    private void assertError(Runnable action, ErrorCode code) {
        AppException error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).hasMessage(code.getMessage()).hasNoCause();
        assertThat(error.getErrorCode()).isEqualTo(code);
    }
}

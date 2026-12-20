package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.exception.RateLimitExceededException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.json.JsonMapper;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class PendingSignupServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T06:00:00Z");
    private static final String PASSWORD = " Original password fixture ";
    private static final String NEW_PASSWORD = " Updated password fixture ";
    @Mock private StringRedisTemplate redis;
    @Mock private RedisScript<List> script;
    @Mock private PasswordEncoder encoder;
    @Mock private ResetMailCipher cipher;
    private final RateLimitProperties properties = new RateLimitProperties("test:pending", null, null, null, null, null, null, null);
    private final JsonMapper json = JsonMapper.builder().build();
    private final SecureRandom random = new SecureRandom() {
        private int sequence;
        @Override public void nextBytes(byte[] bytes) { Arrays.fill(bytes, (byte) ++sequence); }
        @Override public int nextInt(int bound) { return 42; }
    };
    private final RefreshCredentialService secrets = new RefreshCredentialService(random);
    private PendingSignupService service;
    private PendingSignupService.Pending pending;
    private String cookie;

    @BeforeEach void setup() {
        service = new PendingSignupService(redis, script, properties, new CredentialValidator(), new PlayerProfileValidator(),
                encoder, secrets, cipher, json, random, Clock.fixed(NOW, ZoneOffset.UTC),
                new SecretKeySpec(new byte[32], "HmacSHA256"));
        cookie = secrets.generate();
        pending = new PendingSignupService.Pending(com.github.f4b6a3.uuid.UuidCreator.getTimeOrderedEpoch(NOW),
                "member@example.test", "original-hash", "Member", AvatarCode.AVATAR_01, null, null,
                NOW, NOW.plusSeconds(300), NOW.plusSeconds(60), "encrypted-otp-fixture");
    }

    private List<String> reply(PendingSignupService.Pending value) { return List.of("OK", json.writeValueAsString(value), ""); }
    private void respond(List<?> result) {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn((List)result);
    }
    private void error(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException)e).getErrorCode()).isEqualTo(code));
    }

    @Test void createsNormalizedBoundedPendingWithHashProofCiphertextAndFiveMinuteDeadline() {
        when(encoder.encode(PASSWORD)).thenReturn("encoded-hash");
        when(cipher.protect(eq("000042"), any())).thenReturn("ciphertext");
        var capturedPayload = new AtomicReference<String>();
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenAnswer(call -> {
            assertThat(call.<String>getArgument(2)).isEqualTo("CREATE");
            assertThat(call.<List<String>>getArgument(1)).allSatisfy(key -> assertThat(key)
                    .doesNotContain("member@example.test").matches("test:pending:signup:(pending|email):[a-f0-9]{64}"));
            String payload = call.getArgument(5); capturedPayload.set(payload);
            assertThat(call.<String>getArgument(6)).matches("[a-f0-9]{64}").doesNotContain("000042");
            assertThat(call.<String>getArgument(7)).isEqualTo(Long.toString(NOW.plusSeconds(300).toEpochMilli()));
            return List.of("OK", payload, "");
        });
        var result = service.begin(" MEMBER@EXAMPLE.TEST ", PASSWORD, "  New   member ", null, null);
        assertThat(result.pending().email()).isEqualTo("member@example.test");
        assertThat(result.pending().nickname()).isEqualTo("New member");
        assertThat(result.pending().passwordHash()).isEqualTo("encoded-hash");
        assertThat(result.pending().expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(result.pending().avatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        assertThat(result.pending().signupId().version()).isEqualTo(7);
        assertThat(capturedPayload.get()).doesNotContain(PASSWORD, "000042", result.cookie());
        assertThat(result.toString()).doesNotContain(result.cookie(), "encoded-hash");
    }

    @Test void resumesExistingPendingWithoutEncodingGeneratingOrSendingAnything() {
        respond(reply(pending));
        assertThat(service.resume(cookie, null)).isEqualTo(pending);
        verifyNoInteractions(encoder, cipher);
        verify(redis).execute(eq(script), anyList(), eq("READ"), anyString(), eq("REGISTER"));
    }

    @Test void passwordOverwriteDoesNotChangeOtpDeadlineProfileOrResendTime() {
        when(encoder.encode(NEW_PASSWORD)).thenReturn("new-hash");
        var updated = new PendingSignupService.Pending(pending.signupId(), pending.email(), "new-hash", pending.nickname(), pending.avatarCode(),
                null, null, pending.createdAt(), pending.expiresAt(), pending.resendAt(), pending.encryptedOtp());
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(reply(pending), reply(updated));
        var result = service.updatePassword(cookie, NEW_PASSWORD, null);
        assertThat(result.passwordHash()).isEqualTo("new-hash");
        assertThat(result.expiresAt()).isEqualTo(pending.expiresAt());
        assertThat(result.encryptedOtp()).isEqualTo(pending.encryptedOtp());
        assertThat(result.resendAt()).isEqualTo(pending.resendAt());
        verify(redis).execute(eq(script), anyList(), eq("UPDATE"), anyString(), eq("REGISTER"), eq("new-hash"));
        verifyNoInteractions(cipher);
    }

    @Test void concurrentClaimDeniesPasswordUpdateAfterHashingWithoutReturningChangedState() {
        when(encoder.encode(NEW_PASSWORD)).thenReturn("new-hash");
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(reply(pending), List.of("BUSY"));
        error(() -> service.updatePassword(cookie, NEW_PASSWORD, null), ErrorCode.SIGNUP_IN_PROGRESS);
        assertThat(pending.passwordHash()).isEqualTo("original-hash");
        verifyNoInteractions(cipher);
    }

    @Test void invalidEncoderResultCannotCreateRedisState() {
        when(encoder.encode(PASSWORD)).thenReturn("");
        error(() -> service.begin("member@example.test", PASSWORD, "Member", null, null), ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(redis, cipher);
    }

    @Test void invalidOwnershipPreventsPasswordHashing() {
        respond(List.of("INVALID"));
        error(() -> service.updatePassword(cookie, NEW_PASSWORD, null), ErrorCode.INVALID_SIGNUP_SESSION);
        verifyNoInteractions(encoder, cipher);
    }

    @Test void claimReturnsFrozenPasswordAndOnlyMatchingInternalTokenCanCompleteOrRelease() {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenAnswer(call -> {
            String operation = call.getArgument(2);
            if (operation.equals("CLAIM")) return List.of("OK", json.writeValueAsString(pending), call.<String>getArgument(6));
            return List.of("DONE");
        });
        var claim = service.claim(cookie, "000042", null);
        assertThat(claim.pending().passwordHash()).isEqualTo("original-hash");
        assertThat(claim.toString()).doesNotContain(cookie, claim.token());
        service.release(claim, null);
        var retried = service.claim(cookie, "000042", null);
        assertThat(retried.token()).isNotEqualTo(claim.token());
        service.finish(retried, null);
        verify(redis).execute(eq(script), anyList(), eq("RELEASE"), anyString(), eq("REGISTER"), eq(claim.token()));
        verify(redis).execute(eq(script), anyList(), eq("FINISH"), anyString(), eq("REGISTER"), eq(retried.token()));
    }

    @Test void correctCodeRecoveryReturnsExistingFrozenClaimInsteadOfCreatingAnotherOne() {
        respond(List.of("OK", json.writeValueAsString(pending), cookie));
        var recovered = service.recover(cookie, "000042", null);
        assertThat(recovered.pending()).isEqualTo(pending);
        assertThat(recovered.token()).isEqualTo(cookie);
        verify(redis).execute(eq(script), anyList(), eq("RECOVER"), anyString(), eq("REGISTER"), anyString(), anyString());
        verifyNoInteractions(encoder, cipher);
    }

    @ParameterizedTest @CsvSource({"OTP_INVALID,INVALID_SIGNUP_OTP", "BUSY,SIGNUP_IN_PROGRESS", "EXISTS,SIGNUP_PENDING", "INVALID,INVALID_SIGNUP_SESSION", "FORBIDDEN,FORBIDDEN"})
    void mapsDeniedScriptBranchesWithoutExposingPayload(String status, ErrorCode code) {
        respond(List.of(status));
        error(() -> service.claim(cookie, "000042", null), code);
        verifyNoInteractions(encoder, cipher);
    }

    @Test void resendUsesExistingEncryptedOtpAndPreservesAbsoluteExpiry() {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(reply(pending), reply(pending));
        var result = service.resend(cookie, null);
        assertThat(result.encryptedOtp()).isEqualTo(pending.encryptedOtp());
        assertThat(result.expiresAt()).isEqualTo(pending.expiresAt());
        verify(redis).execute(eq(script), anyList(), eq("RESEND"), anyString(), eq("REGISTER"), eq(NOW.plusSeconds(60).toString()));
        verifyNoInteractions(encoder, cipher);
    }

    @Test void resendCooldownReturnsBoundedRetryAfterWithoutExtendingAnything() {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(reply(pending), List.of("COOLDOWN", "59999"));
        assertThatThrownBy(() -> service.resend(cookie, null)).isInstanceOf(RateLimitExceededException.class)
                .satisfies(e -> assertThat(((RateLimitExceededException)e).getRetryAfterSeconds()).isEqualTo(60));
    }

    @Test void guestBindingRejectsAccountPrincipalBeforeAnyRedisAccess() {
        var account = new PlayerPrincipal(java.util.UUID.randomUUID(), PrincipalType.ACCOUNT, java.util.UUID.randomUUID(),
                java.util.UUID.randomUUID(), AccountRole.PLAYER);
        error(() -> service.resume(cookie, account), ErrorCode.FORBIDDEN);
        verifyNoInteractions(redis, encoder, cipher);
    }

    @Test void validGuestResumeRequiresExactPlayerAndFamilyBinding() {
        var guest = new PlayerPrincipal(java.util.UUID.randomUUID(), PrincipalType.GUEST, null, java.util.UUID.randomUUID(), AccountRole.PLAYER);
        var bound = new PendingSignupService.Pending(pending.signupId(), pending.email(), pending.passwordHash(), pending.nickname(),
                pending.avatarCode(), guest.playerId(), guest.authSessionId(), pending.createdAt(), pending.expiresAt(), pending.resendAt(), pending.encryptedOtp());
        respond(reply(bound));
        assertThat(service.resume(cookie, guest)).isEqualTo(bound);
        verify(redis).execute(eq(script), anyList(), eq("READ"), anyString(), eq("UPGRADE:" + guest.playerId() + ":" + guest.authSessionId()));
    }

    @Test void malformedCookieOrOtpCannotReachRedis() {
        error(() -> service.resume("bad-cookie", null), ErrorCode.INVALID_SIGNUP_SESSION);
        error(() -> service.claim(cookie, "123", null), ErrorCode.INVALID_SIGNUP_OTP);
        verifyNoInteractions(redis, encoder, cipher);
    }

    @ParameterizedTest @ValueSource(strings = {"null", "bad-json", "expired", "bad-status", "bad-cooldown"})
    void corruptOrExpiredStoredResultsFailClosedWithoutReturningPendingCredentials(String scenario) {
        switch (scenario) {
            case "null" -> respond(null);
            case "bad-json" -> respond(List.of("OK", "{", ""));
            case "expired" -> respond(reply(new PendingSignupService.Pending(pending.signupId(), pending.email(), pending.passwordHash(),
                    pending.nickname(), pending.avatarCode(), null, null, NOW.minusSeconds(300), NOW, NOW, "ciphertext")));
            case "bad-status" -> respond(List.of("unexpected-private-fixture"));
            case "bad-cooldown" -> respond(List.of("COOLDOWN", "-1"));
            default -> throw new AssertionError(scenario);
        }
        error(() -> service.resume(cookie, null), ErrorCode.SIGNUP_UNAVAILABLE);
    }

    @Test void redisOutageIsNotRetriedOrReportedAsWrongOtp() {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenThrow(new QueryTimeoutException("private-redis-fixture"));
        error(() -> service.claim(cookie, "000042", null), ErrorCode.SIGNUP_UNAVAILABLE);
        verify(redis).execute(eq(script), anyList(), eq("CLAIM"), anyString(), eq("REGISTER"), anyString(), anyString());
    }
}

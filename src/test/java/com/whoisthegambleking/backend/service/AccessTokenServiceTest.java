package com.whoisthegambleking.backend.service;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AccessTokenServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T09:00:00.123456Z");
    // Public deterministic test fixture; never application credentials.
    private static final byte[] KEY = "0123456789abcdef".repeat(2).getBytes(StandardCharsets.US_ASCII);
    private final SecretKey key = new SecretKeySpec(KEY, "HmacSHA256");
    private final SecurityProperties security = new SecurityProperties("https://issuer.test", "web-test",
            null, List.of("http://localhost:5173"));
    private final AuthProperties auth = new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7));
    private final AccessTokenService service = serviceAt(NOW);
    private final Player player = new Player("Guest", AvatarCode.values()[0], NOW.minusSeconds(60));

    @Test
    void issuesGuestWithExactClaimsSignedBySharedKeyAndRedactedResult() throws Exception {
        var session = session(PrincipalType.GUEST, NOW.plus(Duration.ofDays(7)));
        var token = service.issue(player, session);
        var jwt = SignedJWT.parse(token.value());
        assertThat(jwt.verify(new MACVerifier(KEY))).isTrue();
        byte[] wrong = KEY.clone();
        wrong[0] ^= 1;
        assertThat(jwt.verify(new MACVerifier(wrong))).isFalse();
        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.HS256);
        assertThat(jwt.getHeader().getType().toString()).isEqualTo("JWT");
        var claims = jwt.getJWTClaimsSet();
        assertThat(claims.getClaims()).containsOnlyKeys("iss", "aud", "sub", "iat", "exp",
                "principalType", "authSessionId", "roles");
        assertThat(claims.getIssuer()).isEqualTo(security.issuer());
        assertThat(claims.getAudience()).containsExactly(security.audience());
        assertThat(claims.getSubject()).isEqualTo(player.getId().toString());
        assertThat(claims.getStringClaim("principalType")).isEqualTo("GUEST");
        assertThat(claims.getStringClaim("authSessionId")).isEqualTo(session.getId().toString());
        assertThat(claims.getStringListClaim("roles")).containsExactly("PLAYER");
        assertThat(claims.getIssueTime().toInstant()).isEqualTo(Instant.parse("2026-12-06T09:00:00Z"));
        assertThat(token.expiresAt()).isEqualTo(Instant.parse("2026-12-06T09:15:00Z"));
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(token.expiresAt());
        assertThat(token.toString()).contains("[REDACTED]").doesNotContain(token.value());
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.getRevision()).isZero();
        assertThat(player.getAccount()).isNull();
    }

    @ParameterizedTest
    @EnumSource(AccountRole.class)
    void derivesAccountRoleAndIdFromLinkedAccount(AccountRole role) throws Exception {
        var account = new Account("player@example.test", "private-hash", role, NOW.minusSeconds(60));
        player.linkAccount(account, NOW.minusSeconds(30));
        var session = session(PrincipalType.ACCOUNT, NOW.plusSeconds(3600));
        var token = service.issue(player, session);
        var claims = SignedJWT.parse(token.value()).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(player.getId().toString());
        assertThat(claims.getStringClaim("principalType")).isEqualTo("ACCOUNT");
        assertThat(claims.getStringClaim("accountId")).isEqualTo(account.getId().toString());
        assertThat(claims.getStringListClaim("roles")).containsExactly(role.name());
        assertThat(claims.getClaims()).doesNotContainKeys("passwordHash", "email", "nickname", "secretKey");
        assertThat(account.getPasswordHash()).isEqualTo("private-hash");
        assertThat(account.getRevision()).isZero();
    }

    @Test
    void preservesLegacyUuidV4Identifiers() throws Exception {
        UUID playerId = UUID.fromString("c079e6bf-444c-4f13-993f-f769019f8cc6");
        UUID sessionId = UUID.fromString("135de59c-f6fe-471f-9edf-a8c8bf4d625b");
        ReflectionTestUtils.setField(player, "id", playerId);
        var session = session(PrincipalType.GUEST, NOW.plusSeconds(3600));
        ReflectionTestUtils.setField(session, "id", sessionId);
        var claims = SignedJWT.parse(service.issue(player, session).value()).getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(playerId.toString());
        assertThat(claims.getStringClaim("authSessionId")).isEqualTo(sessionId.toString());
    }

    @Test
    void clampsAndFloorsExpiryToFamilyDeadline() throws Exception {
        Instant deadline = NOW.plusSeconds(90);
        var session = session(PrincipalType.GUEST, deadline);
        var token = service.issue(player, session);
        assertThat(token.expiresAt()).isEqualTo(Instant.parse("2026-12-06T09:01:30Z")).isBefore(deadline);
        assertThat(SignedJWT.parse(token.value()).getJWTClaimsSet().getExpirationTime().toInstant())
                .isEqualTo(token.expiresAt());
        assertThat(session.getExpiresAt()).isEqualTo(deadline);
    }

    @Test
    void usesConfiguredAccessLifetime() {
        var shortService = new AccessTokenService(key, security,
                new AuthProperties(Duration.ofMinutes(1), Duration.ofHours(1)), Clock.fixed(NOW, ZoneOffset.UTC));
        var token = shortService.issue(player, session(PrincipalType.GUEST, NOW.plusSeconds(3600)));
        assertThat(token.expiresAt()).isEqualTo(Instant.parse("2026-12-06T09:01:00Z"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "exact-expiry", "revoked", "before-creation", "floor-expired"})
    void rejectsInactiveOrUnrepresentableDeadlineWithoutMutatingSession(String variant) {
        Instant deadline = NOW.plusSeconds(3600);
        if (variant.equals("expired")) deadline = NOW.minusSeconds(1);
        if (variant.equals("exact-expiry")) deadline = NOW;
        if (variant.equals("floor-expired")) deadline = NOW.plusMillis(100);
        var session = session(PrincipalType.GUEST, deadline);
        if (variant.equals("revoked")) session.revoke(NOW);
        Instant revoked = session.getRevokedAt();
        var issuer = variant.equals("before-creation") ? serviceAt(NOW.minusSeconds(61)) : service;
        assertSafeFailure(() -> issuer.issue(player, session), ErrorCode.UNAUTHENTICATED);
        assertThat(session.getExpiresAt()).isEqualTo(deadline);
        assertThat(session.getRevokedAt()).isEqualTo(revoked);
        assertThat(session.getRevision()).isZero();
    }

    @Test
    void acceptsRepresentableExpiryExactlyOneSecondAfterWholeSecondNow() {
        Instant now = NOW.minusNanos(NOW.getNano());
        var session = session(PrincipalType.GUEST, now.plusSeconds(1));
        assertThat(serviceAt(now).issue(player, session).expiresAt()).isEqualTo(now.plusSeconds(1));
    }

    @Test
    void rejectsWrongOwnerEvenWhenBothPlayersAreGuests() {
        var other = new Player("Other", AvatarCode.values()[0], NOW);
        assertSafeFailure(() -> service.issue(other, session(PrincipalType.GUEST, NOW.plusSeconds(60))),
                ErrorCode.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"account-without-link", "guest-with-link", "locked-account"})
    void rejectsStalePrincipalKindAndLockedAccount(String variant) {
        var session = session(variant.equals("guest-with-link") ? PrincipalType.GUEST : PrincipalType.ACCOUNT,
                NOW.plusSeconds(3600));
        if (!variant.equals("account-without-link")) {
            var account = new Account("user@example.test", "private-hash", AccountRole.PLAYER, NOW);
            player.linkAccount(account, NOW);
            if (variant.equals("locked-account")) ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
        }
        assertSafeFailure(() -> service.issue(player, session), ErrorCode.UNAUTHENTICATED);
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.getRevision()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"player", "session", "player-id", "session-id", "owner", "kind", "account-id", "role"})
    void rejectsMissingInternalDataSafely(String field) {
        var session = session(PrincipalType.GUEST, NOW.plusSeconds(60));
        if (field.equals("player-id")) ReflectionTestUtils.setField(player, "id", null);
        if (field.equals("session-id")) ReflectionTestUtils.setField(session, "id", null);
        if (field.equals("owner")) ReflectionTestUtils.setField(session, "player", null);
        if (field.equals("kind")) ReflectionTestUtils.setField(session, "principalType", null);
        if (field.equals("account-id") || field.equals("role")) {
            var account = new Account("user@example.test", "private-hash", AccountRole.PLAYER, NOW);
            ReflectionTestUtils.setField(account, field.equals("role") ? "role" : "id", null);
            player.linkAccount(account, NOW);
            ReflectionTestUtils.setField(session, "principalType", PrincipalType.ACCOUNT);
        }
        assertSafeFailure(() -> service.issue(field.equals("player") ? null : player,
                field.equals("session") ? null : session), ErrorCode.INTERNAL_ERROR);
    }

    @Test
    void signingFailureDoesNotExposeCauseOrChangeFamily() {
        var brokenKey = mock(SecretKey.class);
        when(brokenKey.getEncoded()).thenThrow(new IllegalStateException("private-key-material"));
        var issuer = new AccessTokenService(brokenKey, security, auth, Clock.fixed(NOW, ZoneOffset.UTC));
        var session = session(PrincipalType.GUEST, NOW.plusSeconds(60));
        assertSafeFailure(() -> issuer.issue(player, session), ErrorCode.INTERNAL_ERROR);
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.getRevision()).isZero();
    }

    @Test
    void checkedSigningFailureAlsoReturnsSafeError() {
        var shortKey = new SecretKeySpec(new byte[31], "HmacSHA256");
        var issuer = new AccessTokenService(shortKey, security, auth, Clock.fixed(NOW, ZoneOffset.UTC));
        var session = session(PrincipalType.GUEST, NOW.plusSeconds(60));
        assertSafeFailure(() -> issuer.issue(player, session), ErrorCode.INTERNAL_ERROR);
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.getRevision()).isZero();
    }

    private AccessTokenService serviceAt(Instant instant) {
        return new AccessTokenService(key, security, auth, Clock.fixed(instant, ZoneOffset.UTC));
    }

    private AuthSession session(PrincipalType kind, Instant deadline) {
        return new AuthSession(player, kind, NOW.minusSeconds(60), deadline);
    }

    private void assertSafeFailure(Runnable action, ErrorCode code) {
        AppException error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).hasMessage(code.getMessage()).hasNoCause();
        assertThat(error.getErrorCode()).isEqualTo(code);
        assertThat(error.getDetails()).isEmpty();
    }
}

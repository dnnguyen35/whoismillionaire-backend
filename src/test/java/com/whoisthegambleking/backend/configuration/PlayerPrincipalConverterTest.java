package com.whoisthegambleking.backend.configuration;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.MACSigner;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.PrincipalType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class PlayerPrincipalConverterTest {
    private static final Instant NOW = Instant.parse("2026-12-06T09:00:00Z");
    private static final String PLAYER = "c079e6bf-444c-4f13-993f-f769019f8cc6";
    private static final String SESSION = "019b0000-0000-7000-8000-000000000005";
    private static final String ACCOUNT = "019b0000-0000-7000-8000-000000000004";
    private final PlayerPrincipalConverter converter = new PlayerPrincipalConverter(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void guestAuthenticationHasTypedPrincipalPlayerAuthorityAndUuidAuditName() throws Exception {
        Jwt jwt = jwt(claims());
        var authentication = converter.convert(jwt);
        assertThat(converter.validate(jwt).hasErrors()).isFalse();
        assertThat(authentication.isAuthenticated()).isTrue();
        assertThat(authentication.getPrincipal()).isEqualTo(new PlayerPrincipal(UUID.fromString(PLAYER),
                PrincipalType.GUEST, null, UUID.fromString(SESSION), AccountRole.PLAYER));
        assertThat(authentication.getName()).isEqualTo(PLAYER);
        assertThat(authentication.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_PLAYER");
        assertThat(authentication.getCredentials()).isNull();
        assertThat(authentication.toString()).doesNotContain(jwt.getTokenValue());
    }

    @ParameterizedTest
    @EnumSource(AccountRole.class)
    void accountAuthenticationPreservesAccountAndExactRole(AccountRole role) throws Exception {
        var claims = claims();
        claims.put("principalType", "ACCOUNT");
        claims.put("accountId", ACCOUNT);
        claims.put("roles", List.of(role.name()));
        var authentication = converter.convert(jwt(claims));
        var principal = (PlayerPrincipal) authentication.getPrincipal();
        assertThat(principal.accountId()).isEqualTo(UUID.fromString(ACCOUNT));
        assertThat(principal.principalType()).isEqualTo(PrincipalType.ACCOUNT);
        assertThat(authentication.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_" + role.name());
    }

    @ParameterizedTest
    @ValueSource(strings = {"numeric-issuer", "mixed-audience", "numeric-subject", "noncanonical-subject", "missing-session", "unknown-kind",
            "guest-admin", "guest-account-null", "account-without-id", "multiple-roles", "unknown-role",
            "missing-issued-at", "fractional-issued-at", "future-issued-at", "exact-expiry"})
    void rejectsDistinctIdentityPrivilegeAndTimeRisksWithSafeError(String variant) throws Exception {
        var claims = claims();
        switch (variant) {
            case "numeric-issuer" -> claims.put("iss", 7);
            case "mixed-audience" -> claims.put("aud", List.of("web", 7));
            case "numeric-subject" -> claims.put("sub", 7);
            case "noncanonical-subject" -> claims.put("sub", PLAYER.toUpperCase(java.util.Locale.ROOT));
            case "missing-session" -> claims.remove("authSessionId");
            case "unknown-kind" -> claims.put("principalType", "ADMIN");
            case "guest-admin" -> claims.put("roles", List.of("ADMIN"));
            case "guest-account-null" -> claims.put("accountId", null);
            case "account-without-id" -> claims.put("principalType", "ACCOUNT");
            case "multiple-roles" -> claims.put("roles", List.of("PLAYER", "ADMIN"));
            case "unknown-role" -> claims.put("roles", List.of("SUPERADMIN"));
            case "missing-issued-at" -> claims.remove("iat");
            case "fractional-issued-at" -> claims.put("iat", NOW.getEpochSecond() - 0.5);
            case "future-issued-at" -> claims.put("iat", NOW.plusSeconds(1).getEpochSecond());
            case "exact-expiry" -> claims.put("exp", NOW.getEpochSecond());
            default -> throw new IllegalArgumentException(variant);
        }
        Jwt jwt = jwt(claims);
        assertThat(converter.validate(jwt).hasErrors()).isTrue();
        OAuth2AuthenticationException error = catchThrowableOfType(OAuth2AuthenticationException.class,
                () -> converter.convert(jwt));
        assertThat(error).hasMessage("Invalid JWT claims").hasNoCause();
        assertThat(error.getError().getErrorCode()).isEqualTo("invalid_token");
    }

    private Map<String, Object> claims() {
        var claims = new LinkedHashMap<String, Object>();
        claims.put("iss", "https://issuer.test");
        claims.put("aud", List.of("web"));
        claims.put("sub", PLAYER);
        claims.put("authSessionId", SESSION);
        claims.put("principalType", "GUEST");
        claims.put("roles", List.of("PLAYER"));
        claims.put("iat", NOW.getEpochSecond());
        claims.put("exp", NOW.plusSeconds(900).getEpochSecond());
        return claims;
    }

    private Jwt jwt(Map<String, Object> claims) throws Exception {
        // Signed fixture; production signature checks belong to the decoder.
        var signed = new JWSObject(new JWSHeader(JWSAlgorithm.HS256), new Payload(claims));
        signed.sign(new MACSigner(new byte[32]));
        // Deliberately different converted subject proves original JSON is checked.
        return Jwt.withTokenValue(signed.serialize()).header("alg", "HS256")
                .subject("converted-subject").issuedAt(NOW).expiresAt(NOW.plusSeconds(900)).build();
    }
}

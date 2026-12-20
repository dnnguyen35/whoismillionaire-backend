package com.whoisthegambleking.backend.configuration;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.service.AccessTokenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityConfigurationTest {
    // Public, deterministic test fixture only; never used by application profiles.
    private static final byte[] TEST_KEY = "0123456789abcdef".repeat(4).getBytes(StandardCharsets.US_ASCII);
    private final SecurityConfiguration configuration = new SecurityConfiguration();

    @Test
    void wildcardCorsOriginCannotBeUsedWithCredentialedAuthCookies() {
        var properties = new SecurityProperties("issuer", "audience", null, List.of("*"));
        assertThatThrownBy(() -> configuration.corsConfigurationSource(properties))
                .isInstanceOf(IllegalStateException.class).hasMessage("CORS_ALLOWED_ORIGINS must contain explicit origins");
    }

    @Test
    void issuerAndDecoderShareConfiguredKeyAndRejectAtIssuedExpiry() {
        var properties = properties(Base64.getEncoder().encodeToString(TEST_KEY));
        var key = configuration.jwtSecretKey(properties, new MockEnvironment());
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var issuer = new AccessTokenService(key, properties,
                new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), clock);
        var player = new Player("Guest", AvatarCode.values()[0], NOW);
        var session = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(3600));
        var token = issuer.issue(player, session);
        var decoded = configuration.jwtDecoder(key, properties, clock).decode(token.value());
        assertThat(decoded.getSubject()).isEqualTo(player.getId().toString());
        assertThat(decoded.getClaimAsString("authSessionId")).isEqualTo(session.getId().toString());
        assertThat(decoded.getExpiresAt()).isEqualTo(token.expiresAt());
        var atExpiry = configuration.jwtDecoder(key, properties, Clock.fixed(token.expiresAt(), ZoneOffset.UTC));
        assertThatThrownBy(() -> atExpiry.decode(token.value())).isInstanceOf(JwtException.class);
    }

    @Test
    void acceptsHs256TokenSignedWithConfiguredSecret() throws Exception {
        var result = decoder().decode(sign(JWSAlgorithm.HS256, TEST_KEY,
                claims().audience(List.of("other-app", "gambleking-web")).build()));
        assertThat(result.getSubject()).isEqualTo("019b0000-0000-7000-8000-000000000001");
        assertThat(result.getIssuer().toString()).isEqualTo("https://issuer.test");
        assertThat(result.getAudience()).containsExactly("other-app", "gambleking-web");
        assertThat(result.getClaimAsStringList("roles")).containsExactly("PLAYER");
    }

    @Test
    void rejectsWrongSignature() throws Exception {
        byte[] other = TEST_KEY.clone();
        other[0] ^= 1;
        String token = sign(JWSAlgorithm.HS256, other, claims().build());
        assertThatThrownBy(() -> decoder().decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsOtherHmacAlgorithmsDespiteValidSignatureForSharedKey() throws Exception {
        String token = sign(JWSAlgorithm.HS384, TEST_KEY, claims().build());
        assertThatThrownBy(() -> decoder().decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsUnsignedToken() {
        String token = new PlainJWT(claims().build()).serialize();
        assertThatThrownBy(() -> decoder().decode(token)).isInstanceOf(JwtException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"numericSubject", "numericRoles", "mixedRoles", "stringRoles", "objectRoles", "nullRole"})
    void rejectsInvalidSubjectAndRoleTypesBeforeCoercion(String variant) throws Exception {
        var claims = claims();
        switch (variant) {
            case "numericSubject" -> claims.claim("sub", 7);
            case "numericRoles" -> claims.claim("roles", 7);
            case "mixedRoles" -> claims.claim("roles", List.of("ADMIN", 7));
            case "stringRoles" -> claims.claim("roles", "ADMIN");
            case "objectRoles" -> claims.claim("roles", Map.of("role", "ADMIN"));
            case "nullRole" -> claims.claim("roles", Arrays.asList("ADMIN", null));
            default -> throw new IllegalArgumentException(variant);
        }
        String token = sign(JWSAlgorithm.HS256, TEST_KEY, claims.build());
        assertThatThrownBy(() -> decoder().decode(token)).isInstanceOf(JwtException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "subject", "expired", "exactExpiry", "missingExpiry", "futureNotBefore", "wrongNotBeforeType", "wrongAudienceType"})
    void rejectsInvalidOrMissingClaims(String field) throws Exception {
        var claims = claims();
        switch (field) {
            case "issuer" -> claims.issuer("https://other-issuer.test");
            case "audience" -> claims.audience("other-app");
            case "subject" -> claims.subject(null);
            case "expired" -> claims.expirationTime(Date.from(NOW.minusSeconds(1)));
            case "exactExpiry" -> claims.expirationTime(Date.from(NOW));
            case "missingExpiry" -> claims.expirationTime(null);
            case "futureNotBefore" -> claims.notBeforeTime(Date.from(NOW.plusSeconds(1)));
            case "wrongNotBeforeType" -> claims.claim("nbf", "not-a-timestamp");
            case "wrongAudienceType" -> claims.claim("aud", 7);
            default -> throw new AssertionError(field);
        }
        String token = sign(JWSAlgorithm.HS256, TEST_KEY, claims.build());
        assertThatThrownBy(() -> decoder().decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsMissingProductionKeyEvenIfDevProfileIsAlsoActive() {
        for (String[] profiles : List.of(new String[]{"prod"}, new String[]{"prod", "dev"}, new String[]{"default"})) {
            var environment = new MockEnvironment();
            environment.setActiveProfiles(profiles);
            assertThatThrownBy(() -> configuration.jwtSecretKey(properties(""), environment))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("JWT_SECRET_KEY is required");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "test"})
    void generatesIndependentEphemeralKeysOnlyForLocalProfiles(String profile) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        var first = configuration.jwtSecretKey(properties(null), environment);
        var second = configuration.jwtSecretKey(properties(null), environment);
        assertThat(first.getAlgorithm()).isEqualTo("HmacSHA256");
        assertThat(first.getEncoded()).hasSize(32).isNotEqualTo(second.getEncoded());
    }

    @Test
    void rejectsMalformedAndShortConfiguredSecretInsteadOfFallingBack() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("dev");
        assertThatThrownBy(() -> configuration.jwtSecretKey(properties("invalid-base64!"), environment))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("valid Base64");
        String shortKey = Base64.getEncoder().encodeToString(new byte[31]);
        assertThatThrownBy(() -> configuration.jwtSecretKey(properties(shortKey), environment))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("at least 32");
    }

    @Test
    void acceptsExactly256BitKeyAndRedactsSecretFromPropertiesString() {
        String encoded = Base64.getEncoder().encodeToString(java.util.Arrays.copyOf(TEST_KEY, 32));
        var properties = properties(encoded);
        var key = configuration.jwtSecretKey(properties, new MockEnvironment());
        assertThat(key.getEncoded()).hasSize(32);
        assertThat(properties.toString()).contains("[REDACTED]").doesNotContain(encoded);
    }

    private JwtDecoder decoder() {
        var properties = properties(Base64.getEncoder().encodeToString(TEST_KEY));
        var key = configuration.jwtSecretKey(properties, new MockEnvironment());
        return configuration.jwtDecoder(key, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private SecurityProperties properties(String key) {
        return new SecurityProperties("https://issuer.test", "gambleking-web", key, List.of("http://localhost:5173"));
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer("https://issuer.test").audience("gambleking-web")
                .subject("019b0000-0000-7000-8000-000000000001").issueTime(Date.from(NOW.minusSeconds(1)))
                .notBeforeTime(Date.from(NOW.minusSeconds(1))).expirationTime(Date.from(NOW.plusSeconds(900)))
                .claim("roles", List.of("PLAYER")).claim("principalType", "GUEST")
                .claim("authSessionId", "019b0000-0000-7000-8000-000000000002");
    }

    private String sign(JWSAlgorithm algorithm, byte[] key, JWTClaimsSet claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(algorithm), claims);
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }
}

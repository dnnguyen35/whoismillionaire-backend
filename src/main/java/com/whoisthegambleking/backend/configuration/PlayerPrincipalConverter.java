package com.whoisthegambleking.backend.configuration;

import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.PrincipalType;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class PlayerPrincipalConverter implements Converter<Jwt, AbstractAuthenticationToken> {
    private final Clock clock;

    public PlayerPrincipalConverter(Clock clock) {
        this.clock = clock;
    }

    // Invoked by the decoder after signature verification. Original JSON is needed
    // because Nimbus can coerce subjects and truncate fractional NumericDates.
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        try {
            readPrincipal(jwt);
            return OAuth2TokenValidatorResult.success();
        } catch (OAuth2AuthenticationException exception) {
            return OAuth2TokenValidatorResult.failure(exception.getError());
        }
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        PlayerPrincipal principal = readPrincipal(jwt);
        return UsernamePasswordAuthenticationToken.authenticated(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + principal.role().name())));
    }

    private PlayerPrincipal readPrincipal(Jwt jwt) {
        try {
            Map<String, Object> claims = SignedJWT.parse(jwt.getTokenValue()).getPayload().toJSONObject();
            Object audience = claims.get("aud");
            if (!(claims.get("iss") instanceof String)
                    || !(audience instanceof String || (audience instanceof List<?> values
                    && values.stream().allMatch(String.class::isInstance)))) {
                throw invalidClaims();
            }
            UUID playerId = uuid(claims.get("sub"));
            UUID sessionId = uuid(claims.get("authSessionId"));
            if (!(claims.get("principalType") instanceof String kind)
                    || !(claims.get("roles") instanceof List<?> roles) || roles.size() != 1
                    || !(roles.getFirst() instanceof String roleName)) {
                throw invalidClaims();
            }
            PrincipalType type = PrincipalType.valueOf(kind);
            AccountRole role = AccountRole.valueOf(roleName);
            UUID accountId = null;
            if (type == PrincipalType.GUEST) {
                if (claims.containsKey("accountId") || role != AccountRole.PLAYER) {
                    throw invalidClaims();
                }
            } else {
                accountId = uuid(claims.get("accountId"));
            }
            Instant now = clock.instant();
            Instant issuedAt = numericDate(claims.get("iat"));
            Instant expiresAt = numericDate(claims.get("exp"));
            if (issuedAt.isAfter(now) || !expiresAt.isAfter(now) || !expiresAt.isAfter(issuedAt)
                    || (claims.containsKey("nbf") && numericDate(claims.get("nbf")).isAfter(now))) {
                throw invalidClaims();
            }
            return new PlayerPrincipal(playerId, type, accountId, sessionId, role);
        } catch (ParseException | RuntimeException exception) {
            // Never propagate claim values, parser causes or the token itself.
            throw invalidClaims();
        }
    }

    private UUID uuid(Object value) {
        if (!(value instanceof String text) || text.length() != 36) {
            throw invalidClaims();
        }
        UUID id = UUID.fromString(text);
        if (!id.toString().equals(text)) {
            throw invalidClaims();
        }
        return id;
    }

    private Instant numericDate(Object value) {
        if (!(value instanceof Long) && !(value instanceof Integer)) {
            throw invalidClaims();
        }
        return Instant.ofEpochSecond(((Number) value).longValue());
    }

    private OAuth2AuthenticationException invalidClaims() {
        return new OAuth2AuthenticationException(new OAuth2Error(
                OAuth2ErrorCodes.INVALID_TOKEN, "Invalid JWT claims", null));
    }
}

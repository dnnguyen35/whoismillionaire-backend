package com.whoisthegambleking.backend.service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;

@Service
public class AccessTokenService {
    private final SecretKey jwtSecretKey;
    private final SecurityProperties security;
    private final AuthProperties auth;
    private final Clock clock;

    public AccessTokenService(SecretKey jwtSecretKey, SecurityProperties security,
                              AuthProperties auth, Clock clock) {
        this.jwtSecretKey = jwtSecretKey;
        this.security = security;
        this.auth = auth;
        this.clock = clock;
    }

    // Internal callers must persist the family and hold current player/account locks
    // in their transaction before calling; this issuer performs no database lookup.
    public AccessToken issue(Player player, AuthSession session) {
        Instant now = clock.instant();
        if (player == null || session == null || player.getId() == null || session.getId() == null
                || session.getPlayer() == null || session.getPrincipalType() == null) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (!player.getId().equals(session.getPlayer().getId())) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        if (!session.isActive(now)) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        Account account = player.getAccount();
        if ((session.getPrincipalType() == PrincipalType.GUEST && account != null)
                || (session.getPrincipalType() == PrincipalType.ACCOUNT
                && (account == null || account.getStatus() != AccountStatus.ACTIVE))) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        if (account != null && (account.getId() == null || account.getRole() == null)) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = now.plus(auth.accessLifetime());
        if (expiresAt.isAfter(session.getExpiresAt())) {
            expiresAt = session.getExpiresAt();
        }
        expiresAt = expiresAt.truncatedTo(ChronoUnit.SECONDS);
        if (!expiresAt.isAfter(now)) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        var claims = new JWTClaimsSet.Builder()
                .issuer(security.issuer()).audience(security.audience())
                .subject(player.getId().toString())
                .issueTime(Date.from(issuedAt)).expirationTime(Date.from(expiresAt))
                .claim("principalType", session.getPrincipalType().name())
                .claim("authSessionId", session.getId().toString())
                .claim("roles", List.of(account == null ? "PLAYER" : account.getRole().name()));
        if (account != null) {
            claims.claim("accountId", account.getId().toString());
        }
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256)
                    .type(JOSEObjectType.JWT).build(), claims.build());
            jwt.sign(new MACSigner(jwtSecretKey));
            return new AccessToken(jwt.serialize(), expiresAt);
        } catch (JOSEException | RuntimeException exception) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }

    public record AccessToken(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "AccessToken[value=[REDACTED], expiresAt=" + expiresAt + "]";
        }
    }
}

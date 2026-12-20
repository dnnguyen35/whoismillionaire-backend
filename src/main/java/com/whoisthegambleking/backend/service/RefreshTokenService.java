package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

@Service
public class RefreshTokenService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository tokens;
    private final RefreshCredentialService credentials;
    private final AccessTokenService accessTokens;
    private final Clock clock;

    public RefreshTokenService(LoginIdentityRepository identities, RefreshTokenRepository tokens,
                               RefreshCredentialService credentials, AccessTokenService accessTokens, Clock clock) {
        this.identities = identities;
        this.tokens = tokens;
        this.credentials = credentials;
        this.accessTokens = accessTokens;
        this.clock = clock;
    }

    // Call through the Spring proxy without an outer transaction. Empty means a safe
    // credential denial: translate to 401 only AFTER this transaction has committed,
    // including any reuse revocation. Infrastructure failures must propagate.
    @Transactional
    public Optional<Rotation> rotate(String credential) {
        String hash;
        try {
            hash = credentials.hash(credential);
        } catch (AppException exception) {
            if (exception.getErrorCode() == ErrorCode.INVALID_REFRESH_TOKEN) return Optional.empty();
            throw exception;
        }
        var discovered = tokens.findIdentityByHash(hash);
        if (discovered.isEmpty()) return Optional.empty();
        var identity = discovered.get();
        var currentPlayer = identities.lockCurrentPlayer(identity.playerId());
        if (currentPlayer.isEmpty()) return Optional.empty();
        var player = currentPlayer.get();
        Account account = null;
        if (player.getAccount() != null) {
            var currentAccount = identities.lockCurrentAccount(player.getAccount().getId());
            if (currentAccount.isEmpty()) return Optional.empty();
            account = currentAccount.get();
        }
        if (!Objects.equals(identity.accountId(), account == null ? null : account.getId())) {
            return Optional.empty();
        }
        var currentFamily = tokens.lockCurrentFamily(identity.familyId(), player.getId());
        if (currentFamily.isEmpty()) return Optional.empty();
        var family = currentFamily.get();
        var currentToken = tokens.lockCurrentToken(identity.tokenId(), family.getId());
        if (currentToken.isEmpty()) return Optional.empty();
        var token = currentToken.get();
        Instant now = clock.instant();
        if (!hash.equals(token.getCredentialHash()) || !family.isActive(now) || now.isBefore(token.getCreatedAt())) {
            return Optional.empty();
        }
        if (token.getUsedAt() != null) {
            family.revoke(now);
            return Optional.empty();
        }
        if ((family.getPrincipalType() == PrincipalType.GUEST && account != null)
                || (family.getPrincipalType() == PrincipalType.ACCOUNT
                && (account == null || account.getStatus() != AccountStatus.ACTIVE))) {
            return Optional.empty();
        }
        long nextGeneration;
        try {
            nextGeneration = Math.incrementExact(token.getGeneration());
        } catch (ArithmeticException exception) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        // Sign before mutating: a family near its whole-second JWT expiry may no
        // longer support an access token. Deny without consuming its credential.
        AccessTokenService.AccessToken accessToken;
        try {
            accessToken = accessTokens.issue(player, family);
        } catch (AppException exception) {
            if (exception.getErrorCode() == ErrorCode.UNAUTHENTICATED) return Optional.empty();
            throw exception;
        }
        String successor = credentials.generate();
        var nextToken = new RefreshToken(family, nextGeneration, credentials.hash(successor), now);
        token.markUsed(now);
        tokens.saveAndFlush(nextToken);
        return Optional.of(new Rotation(successor, family.getExpiresAt(), accessToken));
    }

    public record Rotation(String refreshCredential, Instant refreshExpiresAt, AccessTokenService.AccessToken accessToken) {
        @Override
        public String toString() {
            return "Rotation[refreshCredential=[REDACTED], refreshExpiresAt=" + refreshExpiresAt
                    + ", accessToken=" + accessToken + "]";
        }
    }
}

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
import java.util.UUID;

@Service
public class RefreshTokenIssuanceService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository tokens;
    private final RefreshCredentialService credentials;
    private final Clock clock;

    public RefreshTokenIssuanceService(LoginIdentityRepository identities, RefreshTokenRepository tokens,
                                       RefreshCredentialService credentials, Clock clock) {
        this.identities = identities;
        this.tokens = tokens;
        this.credentials = credentials;
        this.clock = clock;
    }

    // Trusted internal IDs only, after the new family is flushed. Joins the caller's
    // transaction; call before unrelated player/account managed-state mutations.
    @Transactional
    public IssuedRefreshToken issueInitial(UUID playerId, UUID familyId) {
        if (playerId == null || familyId == null) {
            throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        var player = identities.lockCurrentPlayer(playerId)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        Account account = null;
        if (player.getAccount() != null) {
            account = identities.lockCurrentAccount(player.getAccount().getId())
                    .orElseThrow(() -> new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        }
        var family = tokens.lockCurrentFamily(familyId, playerId)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        Instant now = clock.instant();
        if (!family.isActive(now)
                || (family.getPrincipalType() == PrincipalType.GUEST && account != null)
                || (family.getPrincipalType() == PrincipalType.ACCOUNT
                && (account == null || account.getStatus() != AccountStatus.ACTIVE))) {
            throw new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
        if (tokens.hasTokensForFamily(familyId)) {
            throw new AppException(ErrorCode.REFRESH_ALREADY_ISSUED);
        }
        String credential = credentials.generate();
        var token = new RefreshToken(family, 0, credentials.hash(credential), now);
        tokens.saveAndFlush(token);
        return new IssuedRefreshToken(credential, family.getExpiresAt());
    }

    public record IssuedRefreshToken(String credential, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedRefreshToken[credential=[REDACTED], expiresAt=" + expiresAt + "]";
        }
    }
}

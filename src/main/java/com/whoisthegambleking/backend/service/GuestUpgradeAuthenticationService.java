package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;

@Service
public class GuestUpgradeAuthenticationService {
    private final GuestUpgradeService upgrade;
    private final LoginIdentityRepository identities;
    private final PlayerRepository players;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository tokens;
    private final RefreshTokenIssuanceService refresh;
    private final AccessTokenService accessTokens;
    private final AuthProperties auth;
    private final Clock clock;

    public GuestUpgradeAuthenticationService(GuestUpgradeService upgrade, LoginIdentityRepository identities,
                                            PlayerRepository players, AuthSessionRepository families,
                                            RefreshTokenRepository tokens, RefreshTokenIssuanceService refresh,
                                            AccessTokenService accessTokens, AuthProperties auth, Clock clock) {
        this.upgrade = upgrade;
        this.identities = identities;
        this.players = players;
        this.families = families;
        this.tokens = tokens;
        this.refresh = refresh;
        this.accessTokens = accessTokens;
        this.auth = auth;
        this.clock = clock;
    }

    @Transactional
    public SignupCompletionService.RegisteredAccount upgrade(PlayerPrincipal principal, String email, String password) {
        if (principal == null || principal.playerId() == null || principal.authSessionId() == null) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        if (principal.principalType() != PrincipalType.GUEST || principal.accountId() != null) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        var player = identities.lockCurrentPlayer(principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (player.getAccount() != null) throw new AppException(ErrorCode.FORBIDDEN);
        var guests = new ArrayList<AuthSession>();
        AuthSession current = null;
        for (var id : tokens.findGuestFamilyIds(player.getId())) {
            var family = tokens.lockCurrentFamily(id, player.getId())
                    .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
            if (family.getPrincipalType() != PrincipalType.GUEST) throw new AppException(ErrorCode.UNAUTHENTICATED);
            guests.add(family);
            if (id.equals(principal.authSessionId())) current = family;
        }
        var now = clock.instant();
        if (current == null || !current.isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (guests.stream().anyMatch(family -> now.isBefore(family.getCreatedAt()))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var profile = upgrade.upgrade(player.getId(), email, password);
        var issuedAt = clock.instant();
        guests.forEach(family -> family.revoke(issuedAt));
        // Flush the account link and retirements before initial issuance refreshes managed rows.
        players.flush();
        var family = families.saveAndFlush(new AuthSession(player, PrincipalType.ACCOUNT, issuedAt, issuedAt.plus(auth.familyLifetime())));
        var credential = refresh.issueInitial(player.getId(), family.getId());
        var accessToken = accessTokens.issue(player, family);
        return new SignupCompletionService.RegisteredAccount(profile, family.getId(), family.getExpiresAt(), accessToken, credential);
    }
}

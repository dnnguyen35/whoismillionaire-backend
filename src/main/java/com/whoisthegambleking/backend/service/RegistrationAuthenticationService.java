package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

@Service
public class RegistrationAuthenticationService {
    private final AccountRegistrationService registration;
    private final PlayerRepository players;
    private final AuthSessionRepository families;
    private final RefreshTokenIssuanceService refresh;
    private final AccessTokenService accessTokens;
    private final AuthProperties auth;
    private final Clock clock;

    public RegistrationAuthenticationService(AccountRegistrationService registration, PlayerRepository players,
                                              AuthSessionRepository families, RefreshTokenIssuanceService refresh,
                                              AccessTokenService accessTokens, AuthProperties auth, Clock clock) {
        this.registration = registration;
        this.players = players;
        this.families = families;
        this.refresh = refresh;
        this.accessTokens = accessTokens;
        this.auth = auth;
        this.clock = clock;
    }

    @Transactional
    public SignupCompletionService.RegisteredAccount register(String email, String password, String nickname, AvatarCode avatarCode) {
        var profile = registration.register(email, password, nickname, avatarCode);
        // Persist the new player/link before initial issuance refreshes managed rows under locks.
        players.flush();
        var player = players.getReferenceById(profile.playerId());
        Instant now = clock.instant();
        var family = families.saveAndFlush(new AuthSession(player, PrincipalType.ACCOUNT, now, now.plus(auth.familyLifetime())));
        var credential = refresh.issueInitial(player.getId(), family.getId());
        // Initial issuance holds current player/account/family locks in this transaction.
        var accessToken = accessTokens.issue(player, family);
        return new SignupCompletionService.RegisteredAccount(profile, family.getId(), family.getExpiresAt(), accessToken, credential);
    }

}

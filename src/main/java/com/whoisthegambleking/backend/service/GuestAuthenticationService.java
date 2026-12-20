package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class GuestAuthenticationService {
    private final GuestPlayerService guests;
    private final PlayerRepository players;
    private final AuthSessionRepository families;
    private final RefreshTokenIssuanceService refresh;
    private final AccessTokenService accessTokens;
    private final AuthProperties auth;
    private final Clock clock;

    public GuestAuthenticationService(GuestPlayerService guests, PlayerRepository players,
                                              AuthSessionRepository families, RefreshTokenIssuanceService refresh,
                                              AccessTokenService accessTokens, AuthProperties auth, Clock clock) {
        this.guests = guests;
        this.players = players;
        this.families = families;
        this.refresh = refresh;
        this.accessTokens = accessTokens;
        this.auth = auth;
        this.clock = clock;
    }

    @Transactional
    public AuthenticatedGuest authenticate(String nickname, AvatarCode avatarCode) {
        var profile = guests.create(nickname, avatarCode);
        // Persist the new player/link before initial issuance refreshes managed rows under locks.
        players.flush();
        var player = players.getReferenceById(profile.playerId());
        Instant now = clock.instant();
        var family = families.saveAndFlush(new AuthSession(player, PrincipalType.GUEST, now, now.plus(auth.familyLifetime())));
        var credential = refresh.issueInitial(player.getId(), family.getId());
        // Initial issuance holds current player/account/family locks in this transaction.
        var accessToken = accessTokens.issue(player, family);
        return new AuthenticatedGuest(profile, family.getId(), family.getExpiresAt(), accessToken, credential);
    }

    public record AuthenticatedGuest(PlayerProfileResponse player, UUID authSessionId, Instant sessionExpiresAt,
                                     AccessTokenService.AccessToken accessToken,
                                     RefreshTokenIssuanceService.IssuedRefreshToken refresh) {
        @Override
        public String toString() { return "AuthenticatedGuest[credentials=[REDACTED]]"; }
    }
}

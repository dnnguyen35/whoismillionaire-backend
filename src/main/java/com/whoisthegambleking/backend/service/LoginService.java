package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class LoginService {
    private final LoginIdentityRepository identities;
    private final AuthSessionRepository sessions;
    private final CredentialValidator credentials;
    private final LoginCredentialVerifier verifier;
    private final AccessTokenService tokens;
    private final PlayerMapper mapper;
    private final AuthProperties auth;
    private final Clock clock;

    public LoginService(LoginIdentityRepository identities, AuthSessionRepository sessions,
                        CredentialValidator credentials, LoginCredentialVerifier verifier,
                        AccessTokenService tokens, PlayerMapper mapper, AuthProperties auth, Clock clock) {
        this.identities = identities;
        this.sessions = sessions;
        this.credentials = credentials;
        this.verifier = verifier;
        this.tokens = tokens;
        this.mapper = mapper;
        this.auth = auth;
        this.clock = clock;
    }

    // Internal only. Future HTTP orchestration joins this transaction to add refresh
    // credentials; call before making changes to player/account managed state.
    @Transactional
    public LoginResult login(String email, String password) {
        String normalizedEmail = credentials.normalizeEmail(email);
        verifier.validateInput(password);
        UUID playerId = identities.findPlayerIdByEmail(normalizedEmail)
                .orElseThrow(() -> invalidCredentials(password));
        var player = identities.lockCurrentPlayer(playerId)
                .orElseThrow(() -> invalidCredentials(password));
        var linkedAccount = player.getAccount();
        if (linkedAccount == null) {
            throw invalidCredentials(password);
        }
        var account = identities.lockCurrentAccount(linkedAccount.getId())
                .orElseThrow(() -> invalidCredentials(password));
        if (!normalizedEmail.equals(account.getEmail())) {
            throw invalidCredentials(password);
        }
        // Match even for locked accounts, avoiding a cheap credential-denial path.
        boolean matched = verifier.matches(password, account.getPasswordHash());
        if (!matched || account.getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        Instant now = clock.instant();
        var session = new AuthSession(player, PrincipalType.ACCOUNT, now, now.plus(auth.familyLifetime()));
        sessions.saveAndFlush(session);
        var accessToken = tokens.issue(player, session);
        return new LoginResult(mapper.toResponse(player), session.getId(), session.getExpiresAt(), accessToken);
    }

    private AppException invalidCredentials(String password) {
        verifier.matches(password, null);
        return new AppException(ErrorCode.INVALID_CREDENTIALS);
    }

    public record LoginResult(PlayerProfileResponse player, UUID authSessionId, Instant sessionExpiresAt,
                              AccessTokenService.AccessToken accessToken) {}
}

package com.whoisthegambleking.backend.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoginAuthenticationService {
    private final LoginService login;
    private final RefreshTokenIssuanceService refresh;

    public LoginAuthenticationService(LoginService login, RefreshTokenIssuanceService refresh) {
        this.login = login;
        this.refresh = refresh;
    }

    @Transactional
    public AuthenticatedLogin authenticate(String email, String password) {
        var result = login.login(email, password);
        var credential = refresh.issueInitial(result.player().playerId(), result.authSessionId());
        return new AuthenticatedLogin(result, credential);
    }

    public record AuthenticatedLogin(LoginService.LoginResult login,
                                     RefreshTokenIssuanceService.IssuedRefreshToken refresh) {
        @Override
        public String toString() { return "AuthenticatedLogin[credentials=[REDACTED]]"; }
    }
}

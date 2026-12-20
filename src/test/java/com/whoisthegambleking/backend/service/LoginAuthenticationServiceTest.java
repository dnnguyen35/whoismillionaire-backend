package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LoginAuthenticationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T16:00:00Z");
    private static final String EMAIL = " Login@EXAMPLE.TEST ";
    private static final String PASSWORD = " Exact password fixture ";
    private static final UUID PLAYER_ID = UUID.fromString("019b0000-0000-7000-8000-000000000001");
    private static final UUID FAMILY_ID = UUID.fromString("019b0000-0000-7000-8000-000000000002");
    @Mock private LoginService login;
    @Mock private RefreshTokenIssuanceService refresh;

    @Test
    void successfulAuthenticationPreservesProfileTokensAndExactCredentialInput() {
        var loginResult = loginResult();
        var credential = new RefreshTokenIssuanceService.IssuedRefreshToken("refresh-fixture", NOW.plusSeconds(604800));
        when(login.login(EMAIL, PASSWORD)).thenReturn(loginResult);
        when(refresh.issueInitial(PLAYER_ID, FAMILY_ID)).thenReturn(credential);
        var result = service().authenticate(EMAIL, PASSWORD);
        assertThat(result.login()).isSameAs(loginResult);
        assertThat(result.refresh()).isSameAs(credential);
        assertThat(result.login().player().playerId()).isEqualTo(PLAYER_ID);
        assertThat(result.toString()).contains("[REDACTED]").doesNotContain(PASSWORD, credential.credential());
    }

    @Test
    void deniedLoginCannotIssueRefreshCredential() {
        var failure = new AppException(ErrorCode.INVALID_CREDENTIALS);
        when(login.login(EMAIL, PASSWORD)).thenThrow(failure);
        assertThatThrownBy(() -> service().authenticate(EMAIL, PASSWORD)).isSameAs(failure);
        verifyNoInteractions(refresh);
    }

    @Test
    void initialIssuanceFailurePropagatesInsteadOfReturningPartialAuthentication() {
        when(login.login(EMAIL, PASSWORD)).thenReturn(loginResult());
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(refresh.issueInitial(PLAYER_ID, FAMILY_ID)).thenThrow(failure);
        assertThatThrownBy(() -> service().authenticate(EMAIL, PASSWORD)).isSameAs(failure);
    }

    private LoginAuthenticationService service() { return new LoginAuthenticationService(login, refresh); }

    private LoginService.LoginResult loginResult() {
        return new LoginService.LoginResult(new PlayerProfileResponse(PLAYER_ID, "Player", AvatarCode.AVATAR_01, NOW, NOW),
                FAMILY_ID, NOW.plusSeconds(604800), new AccessTokenService.AccessToken("access-fixture", NOW.plusSeconds(900)));
    }
}

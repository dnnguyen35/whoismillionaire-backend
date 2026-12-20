package com.whoisthegambleking.backend.controller;

import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.JWTClaimsSet;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.PasswordRecoveryService;
import com.whoisthegambleking.backend.service.ResetMailCipher;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import javax.crypto.SecretKey;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoginLifecycleIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private SecretKey key;
    @Autowired private PasswordRecoveryService recovery;
    @Autowired private ResetMailCipher cipher;
    @Autowired private PasswordEncoder encoder;

    @Test void loginRotationAndAllSessionLogoutRetainAccessOnlyUntilExactExpiry() throws Exception {
        var registered = register();
        var login = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(login).get("player").get("playerId")).isEqualTo(data(registered).get("player").get("playerId"));
        assertThat(data(login).get("authSessionId")).isNotEqualTo(data(registered).get("authSessionId"));
        var rotated = mvc.perform(authPost("/api/auth/refresh", "").cookie(login.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(authPost("/api/auth/logout-all", "").header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isOk());
        mvc.perform(authPost("/api/auth/refresh", "").cookie(registered.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isOk());
        var claims = new JWTClaimsSet.Builder(SignedJWT.parse(data(rotated).get("accessToken").asString()).getJWTClaimsSet())
                .issueTime(Date.from(NOW.minusSeconds(900))).expirationTime(Date.from(NOW)).build();
        var expired = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims); expired.sign(new MACSigner(key));
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired.serialize()))
                .andExpect(status().isUnauthorized());
    }

    @Test void overlappingLogoutAndRotationLeaveNoUsableRefreshSuccessor() throws Exception {
        var account = register(); var player = UUID.fromString(data(account).get("player").get("playerId").asString());
        var logout = authPost("/api/auth/logout", "").header(HttpHeaders.AUTHORIZATION, bearer(account));
        var refresh = authPost("/api/auth/refresh", "").cookie(account.getResponse().getCookie(cookies.refreshName()));
        List<MvcResult> results = contend(player, List.of(() -> mvc.perform(logout).andReturn(), () -> mvc.perform(refresh).andReturn()));
        assertThat(results.get(0).getResponse().getStatus()).isEqualTo(200);
        assertThat(results.get(1).getResponse().getStatus()).isIn(200, 401);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL", Integer.class)).isZero();
        if (results.get(1).getResponse().getStatus() == 200) {
            mvc.perform(authPost("/api/auth/refresh", "").cookie(results.get(1).getResponse().getCookie(cookies.refreshName())))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test void overlappingResetAttemptsConsumeTheCredentialExactlyOnce() throws Exception {
        var account = register(); var player = UUID.fromString(data(account).get("player").get("playerId").asString());
        mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"member@example.test\"}")).andExpect(status().isAccepted());
        var row = jdbc.queryForMap("SELECT t.id, m.encrypted_credential FROM password_reset_tokens t JOIN password_mail_outbox m ON m.reset_token_id=t.id");
        var raw = cipher.reveal((String)row.get("ENCRYPTED_CREDENTIAL"), (UUID)row.get("ID"));
        List<String> outcomes = contend(player, List.of(
                () -> reset(raw, " First replacement password 123 "),
                () -> reset(raw, " Second replacement password 123 ")));
        assertThat(outcomes.stream().filter("denied"::equals).count()).isEqualTo(1);
        var winner = outcomes.stream().filter(value -> !value.equals("denied")).findFirst().orElseThrow();
        assertThat(encoder.matches(winner, jdbc.queryForObject("SELECT password_hash FROM accounts", String.class))).isTrue();
        assertThat(jdbc.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_tokens", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL", Integer.class)).isZero();
    }

    @Test void lockedAccountCannotLoginOrRefreshButPriorStatelessAccessKeepsItsExpiryPolicy() throws Exception {
        var account = register(); jdbc.update("UPDATE accounts SET status='LOCKED'");
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isUnauthorized());
        mvc.perform(authPost("/api/auth/refresh", "").cookie(account.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(account))).andExpect(status().isOk());
    }

    private String reset(String credential, String password) {
        try { recovery.reset(credential, password); return password; }
        catch (AppException exception) {
            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_RESET_TOKEN);
            return "denied";
        }
    }
}

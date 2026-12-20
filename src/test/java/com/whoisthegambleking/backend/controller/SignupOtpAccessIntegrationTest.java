package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.service.PasswordMailSender;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SignupOtpAccessIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PasswordMailSender mail;
    @Autowired private PasswordEncoder encoder;
    private String body(String password) { return json.writeValueAsString(Map.of("email", "new@example.test", "password", password, "nickname", "New player")); }
    private MvcResult start() throws Exception {
        return mvc.perform(authPost("/api/auth/register", body(PASSWORD))).andExpect(status().isAccepted()).andReturn();
    }
    private Cookie cookie(MvcResult start) { return start.getResponse().getCookie(cookies.signupName()); }
    private String otp(Cookie cookie) { return signupRedis.otp(cookie.getValue(), signupSecrets, signupCipher); }
    private MvcResult complete(Cookie cookie, String otp, int expected) throws Exception {
        return mvc.perform(authPost("/api/auth/register/verify", json.writeValueAsString(Map.of("otp", otp))).cookie(cookie))
                .andExpect(status().is(expected)).andReturn();
    }

    @Test void beginsWithoutDatabaseWritesAndOnlyVerificationCommitsReceiptTokensAndCookies() throws Exception {
        var before = snapshot(); var started = start(); var cookie = cookie(started); var code = otp(cookie);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(data(started).propertyNames()).containsExactlyInAnyOrder("expiresAt", "resendAt");
        assertThat(started.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(1);
        assertThat(cookie.isHttpOnly()).isTrue(); assertThat(cookie.getMaxAge()).isEqualTo(300);
        assertThat(started.getResponse().getContentAsString()).doesNotContain(cookie.getValue(), code, PASSWORD, "new@example.test");
        verify(mail).sendSignupCode("new@example.test", code, NOW.plusSeconds(300));
        var verified = complete(cookie, code, 201);
        assertThat(data(verified).get("accessToken").asString()).isNotBlank();
        assertThat(verified.getResponse().getCookie(cookies.signupName()).getMaxAge()).isZero();
        assertThat(verified.getResponse().getCookie(cookies.refreshName()).isHttpOnly()).isTrue();
        var row = jdbc.queryForMap("SELECT * FROM accounts");
        assertThat(row.get("SIGNUP_ID")).isNotNull();
        assertThat(row.get("SIGNUP_OWNER_HASH")).isEqualTo(signupSecrets.hash(cookie.getValue()));
        assertThat(row.get("EMAIL_VERIFIED_AT")).isNotNull();
        assertThat(signupRedis.size()).isZero();
    }

    @Test void continuationChangesOnlyPasswordAndCompletionUsesLatestHash() throws Exception {
        var started = start(); var cookie = cookie(started); String code = otp(cookie);
        String replacement = " Replacement password fixture ";
        var resumed = mvc.perform(authPost("/api/auth/register", body(replacement)).cookie(cookie))
                .andExpect(status().isAccepted()).andReturn();
        assertThat(data(resumed)).isEqualTo(data(started));
        assertThat(resumed.getResponse().getCookie(cookies.signupName()).getValue()).isEqualTo(cookie.getValue());
        verify(mail, times(1)).sendSignupCode(anyString(), anyString(), any());
        complete(cookie, code, 201);
        var hash = jdbc.queryForObject("SELECT password_hash FROM accounts", String.class);
        assertThat(encoder.matches(replacement, hash)).isTrue(); assertThat(encoder.matches(PASSWORD, hash)).isFalse();
    }

    @Test void reloadAndResendPreserveCodeAndOriginalExpiryWithCooldown() throws Exception {
        var started = start(); var cookie = cookie(started); String code = otp(cookie);
        var resumed = mvc.perform(get("/api/auth/register").cookie(cookie)).andExpect(status().isOk()).andReturn();
        assertThat(data(resumed)).isEqualTo(data(started));
        mvc.perform(authPost("/api/auth/register/resend", "").cookie(cookie)).andExpect(status().isTooManyRequests());
        signupRedis.allowResend(cookie.getValue(), signupSecrets);
        var resent = mvc.perform(authPost("/api/auth/register/resend", "").cookie(cookie)).andExpect(status().isOk()).andReturn();
        assertThat(data(resent).get("expiresAt")).isEqualTo(data(started).get("expiresAt"));
        verify(mail, times(2)).sendSignupCode("new@example.test", code, NOW.plusSeconds(300));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isZero();
    }

    @Test void wrongCodeDoesNotCreateAccountAndValidRetryStillWorks() throws Exception {
        var started = start(); var cookie = cookie(started); var code = otp(cookie);
        var before = snapshot(); complete(cookie, code.equals("000000") ? "000001" : "000000", 400);
        assertThat(snapshot()).isEqualTo(before); complete(cookie, code, 201);
    }

    @Test void expiredSessionAndDuplicateCookieAreRejectedWithoutDatabaseWrites() throws Exception {
        var started = start(); var cookie = cookie(started); String code = otp(cookie); var before = snapshot();
        mvc.perform(authPost("/api/auth/register/verify", json.writeValueAsString(Map.of("otp", code))).cookie(cookie, cookie))
                .andExpect(status().isUnauthorized());
        signupRedis.expire(cookie.getValue(), signupSecrets);
        var result = complete(cookie, code, 401);
        assertThat(result.getResponse().getCookie(cookies.signupName()).getMaxAge()).isZero();
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"{\"otp\":123456}", "{\"otp\":\"123456\",\"email\":\"foreign@example.test\"}"})
    void strictVerifyBodyCannotCoerceCodeOrSelectAnotherEmail(String input) throws Exception {
        var started = start(); var before = snapshot();
        mvc.perform(authPost("/api/auth/register/verify", input).cookie(cookie(started))).andExpect(status().isBadRequest());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anotherGuestCannotUseThePendingUpgradeCookie() throws Exception {
        var owner = guest(); var other = guest();
        var started = mvc.perform(authPost("/api/auth/upgrade", json.writeValueAsString(Map.of("email", "new@example.test", "password", PASSWORD)))
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isAccepted()).andReturn();
        var before = snapshot();
        mvc.perform(get("/api/auth/upgrade").cookie(cookie(started)).header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isForbidden());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void mailFailureReturns503ButKeepsCookieForTheAlreadyCreatedPendingSession() throws Exception {
        doThrow(new IllegalStateException("private SMTP detail")).when(mail).sendSignupCode(any(), any(), any());
        var before = snapshot();
        var started = mvc.perform(authPost("/api/auth/register", body(PASSWORD))).andExpect(status().isServiceUnavailable()).andReturn();
        assertThat(cookie(started)).isNotNull();
        mvc.perform(get("/api/auth/register").cookie(cookie(started))).andExpect(status().isOk());
        assertThat(started.getResponse().getCookie(cookies.refreshName())).isNull();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void committedSignupSurvivesRedisCleanupFailureAndRetryDoesNotCreateAnotherAccountOrTokens() throws Exception {
        var started = start(); var cookie = cookie(started); String code = otp(cookie);
        signupRedis.failFinish = true;
        complete(cookie, code, 201); var before = snapshot();
        var replay = complete(cookie, code, 409);
        assertThat(body(replay).get("error").get("errorCode").asString()).isEqualTo("SIGNUP_ALREADY_COMPLETED");
        assertThat(replay.getResponse().getCookie(cookies.signupName()).getMaxAge()).isZero();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void confirmedDatabaseRollbackReleasesClaimAndAllowsRetryWithSameCode() throws Exception {
        var started = start(); var cookie = cookie(started); String code = otp(cookie);
        doThrow(new com.whoisthegambleking.backend.exception.AppException(com.whoisthegambleking.backend.enums.ErrorCode.INTERNAL_ERROR))
                .when(accessTokens).issue(any(), any());
        var before = snapshot(); var result = complete(cookie, code, 500);
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        doCallRealMethod().when(accessTokens).issue(any(), any()); complete(cookie, code, 201);
    }

    @Test void receiptConstraintsRejectPartialOrDuplicateMetadataAndPreserveAccount() throws Exception {
        var started = start(); var cookie = cookie(started); complete(cookie, otp(cookie), 201); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET email_verified_at=NULL"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO accounts(id,email,password_hash,role,status,created_at,updated_at,password_changed_at,signup_id,signup_owner_hash,email_verified_at) SELECT ?, 'duplicate@example.test',password_hash,role,status,created_at,updated_at,password_changed_at,signup_id,signup_owner_hash,email_verified_at FROM accounts", com.github.f4b6a3.uuid.UuidCreator.getTimeOrderedEpoch(NOW)))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }
}

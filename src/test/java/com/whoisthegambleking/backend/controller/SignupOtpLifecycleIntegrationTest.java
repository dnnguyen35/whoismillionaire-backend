package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.PasswordMailSender;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SignupOtpLifecycleIntegrationTest extends AuthenticationHttpSupport {
    private static final String EMAIL = "verified@example.test";
    private static final String REPLACEMENT = " Replacement password fixture 456 ";
    @Autowired private PasswordEncoder encoder;
    @Autowired private PasswordMailSender mail;

    private String registrationBody(String password) {
        return json.writeValueAsString(Map.of("email", EMAIL, "password", password, "nickname", "Verified player"));
    }

    private Cookie start() throws Exception {
        return mvc.perform(authPost("/api/auth/register", registrationBody(PASSWORD)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getCookie(cookies.signupName());
    }

    private String code(Cookie cookie) { return signupRedis.otp(cookie.getValue(), signupSecrets, signupCipher); }
    private String otpBody(String code) { return json.writeValueAsString(Map.of("otp", code)); }

    @Test
    void verificationFreezesPasswordBeforeDelayedOverwriteAndDeniesConcurrentVerification() throws Exception {
        var cookie = start(); var code = code(cookie);
        var overwrite = authPost("/api/auth/register", registrationBody(REPLACEMENT)).cookie(cookie);
        var verification = authPost("/api/auth/register/verify", otpBody(code)).cookie(cookie);
        var duplicate = authPost("/api/auth/register/verify", otpBody(code)).cookie(cookie);
        var updateReady = new CountDownLatch(1); var allowUpdate = new CountDownLatch(1);
        var completing = new CountDownLatch(1); var allowCommit = new CountDownLatch(1);
        doAnswer(call -> {
            if ("UPDATE".equals(call.getArgument(2))) {
                updateReady.countDown(); await(allowUpdate);
            }
            return signupRedis.execute(call.getArgument(1), Arrays.copyOfRange(call.getArguments(), 2, call.getArguments().length));
        }).when(redis).execute(eq(pendingScript), anyList(), any(Object[].class));
        doAnswer(call -> {
            completing.countDown(); await(allowCommit); return call.callRealMethod();
        }).when(accessTokens).issue(any(), any());
        var executor = Executors.newFixedThreadPool(2);
        try {
            var updating = executor.submit(() -> mvc.perform(overwrite).andReturn());
            await(updateReady); // Hashing has finished, but UPDATE has not reached the store.
            var verifying = executor.submit(() -> mvc.perform(verification).andReturn());
            await(completing); // Frozen claim, DB writes still uncommitted.
            allowUpdate.countDown();
            var denied = updating.get(10, TimeUnit.SECONDS);
            assertThat(denied.getResponse().getStatus()).isEqualTo(409);
            assertThat(body(denied).get("error").get("errorCode").asString()).isEqualTo("SIGNUP_IN_PROGRESS");
            mvc.perform(duplicate).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error.errorCode").value("SIGNUP_IN_PROGRESS"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isZero();
            allowCommit.countDown();
            var completed = verifying.get(10, TimeUnit.SECONDS);
            assertThat(completed.getResponse().getStatus()).isEqualTo(201);
            String hash = jdbc.queryForObject("SELECT password_hash FROM accounts", String.class);
            assertThat(encoder.matches(PASSWORD, hash)).isTrue();
            assertThat(encoder.matches(REPLACEMENT, hash)).isFalse();
            for (String table : List.of("accounts", "players", "auth_sessions", "refresh_tokens")) {
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isEqualTo(1);
            }
            var beforeReplay = snapshot();
            mvc.perform(authPost("/api/auth/register/verify", otpBody(code)).cookie(cookie)).andExpect(status().isUnauthorized());
            assertThat(snapshot()).isEqualTo(beforeReplay);
        } finally {
            allowUpdate.countDown(); allowCommit.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void resumedGuestUpgradeUsesCurrentProfileAndLatestPasswordThenSupportsReceiptRecoveryLoginAndRefresh() throws Exception {
        var guest = guest(); String playerId = data(guest).get("player").get("playerId").asString();
        var started = mvc.perform(authPost("/api/auth/upgrade", json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD)))
                .header(HttpHeaders.AUTHORIZATION, bearer(guest))).andExpect(status().isAccepted()).andReturn();
        var cookie = started.getResponse().getCookie(cookies.signupName()); String code = code(cookie);
        mvc.perform(patch("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(guest))
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"Changed while pending\",\"avatarCode\":\"AVATAR_03\"}"))
                .andExpect(status().isOk());
        var rotated = mvc.perform(authPost("/api/auth/refresh", "").cookie(guest.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isOk()).andReturn();
        var resumed = mvc.perform(get("/api/auth/upgrade").cookie(cookie).header(HttpHeaders.AUTHORIZATION, bearer(rotated)))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(resumed)).isEqualTo(data(started));
        mvc.perform(authPost("/api/auth/upgrade", json.writeValueAsString(Map.of("email", EMAIL, "password", REPLACEMENT)))
                .cookie(cookie).header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isAccepted());
        verify(mail, times(1)).sendSignupCode(anyString(), anyString(), any());
        signupRedis.failFinish = true;
        var upgraded = mvc.perform(authPost("/api/auth/upgrade/verify", otpBody(code)).cookie(cookie)
                .header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isOk()).andReturn();
        assertThat(data(upgraded).get("player").get("playerId").asString()).isEqualTo(playerId);
        assertThat(data(upgraded).get("player").get("nickname").asString()).isEqualTo("Changed while pending");
        assertThat(data(upgraded).get("player").get("avatarCode").asString()).isEqualTo("AVATAR_03");
        var committed = snapshot(); signupRedis.failFinish = false;
        mvc.perform(authPost("/api/auth/upgrade/verify", otpBody(code)).cookie(cookie)
                .header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.errorCode").value("SIGNUP_ALREADY_COMPLETED"));
        assertThat(snapshot()).isEqualTo(committed);
        assertThat(signupRedis.size()).isZero();
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD))))
                .andExpect(status().isUnauthorized());
        var login = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", EMAIL, "password", REPLACEMENT))))
                .andExpect(status().isOk()).andReturn();
        var refreshed = mvc.perform(authPost("/api/auth/refresh", "").cookie(login.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(refreshed)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.playerId").value(playerId));
        mvc.perform(authPost("/api/auth/refresh", "").cookie(rotated.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM players", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);
    }

    @Test
    void failedRollbackCleanupStaysFrozenUntilExpiryAndFreshSignupCanThenComplete() throws Exception {
        var cookie = start(); String code = code(cookie); var before = snapshot();
        signupRedis.failRelease = true;
        doThrow(new AppException(ErrorCode.INTERNAL_ERROR)).when(accessTokens).issue(any(), any());
        mvc.perform(authPost("/api/auth/register/verify", otpBody(code)).cookie(cookie)).andExpect(status().isInternalServerError());
        assertThat(snapshot()).isEqualTo(before);
        doCallRealMethod().when(accessTokens).issue(any(), any());
        mvc.perform(authPost("/api/auth/register/verify", otpBody(code)).cookie(cookie)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.errorCode").value("SIGNUP_IN_PROGRESS"));
        assertThat(snapshot()).isEqualTo(before);
        signupRedis.expire(cookie.getValue(), signupSecrets);
        var fresh = mvc.perform(authPost("/api/auth/register", registrationBody(REPLACEMENT)).cookie(cookie))
                .andExpect(status().isAccepted()).andReturn().getResponse().getCookie(cookies.signupName());
        assertThat(fresh.getValue()).isNotEqualTo(cookie.getValue());
        mvc.perform(authPost("/api/auth/register/verify", otpBody(code(fresh))).cookie(fresh)).andExpect(status().isCreated());
        assertThat(encoder.matches(REPLACEMENT, jdbc.queryForObject("SELECT password_hash FROM accounts", String.class))).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);
    }

    @Test
    void knowingReservedEmailWithoutOwnerCookieCannotReplacePasswordOrCreateAnotherAccount() throws Exception {
        var cookie = start(); String code = code(cookie); var pending = signupRedis.pending(cookie.getValue(), signupSecrets);
        var before = snapshot();
        mvc.perform(authPost("/api/auth/register", registrationBody(REPLACEMENT))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.errorCode").value("SIGNUP_PENDING"));
        assertThat(signupRedis.pending(cookie.getValue(), signupSecrets)).isEqualTo(pending);
        assertThat(snapshot()).isEqualTo(before);
        verify(mail, times(1)).sendSignupCode(anyString(), anyString(), any());
        mvc.perform(authPost("/api/auth/register/verify", otpBody(code)).cookie(cookie)).andExpect(status().isCreated());
        assertThat(encoder.matches(PASSWORD, jdbc.queryForObject("SELECT password_hash FROM accounts", String.class))).isTrue();
        assertThat(signupRedis.size()).isZero();
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    }
}

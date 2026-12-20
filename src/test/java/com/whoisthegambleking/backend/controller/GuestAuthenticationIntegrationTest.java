package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class GuestAuthenticationIntegrationTest extends AuthenticationHttpSupport {
    @Test
    void commitsGuestFamilyAndHashBeforeReturningSharedJwtAndCookies() throws Exception {
        var result = guest();
        var data = data(result);
        var token = decoder.decode(data.get("accessToken").asString());
        assertThat(token.getClaimAsString("principalType")).isEqualTo("GUEST");
        assertThat(token.hasClaim("accountId")).isFalse();
        assertThat(token.getSubject()).isEqualTo(data.get("player").get("playerId").asString());
        assertThat(data.get("player").get("nickname").asString()).isEqualTo("Guest player");
        assertThat(data.get("player").get("avatarCode").asString()).isEqualTo("AVATAR_01");
        assertThat(jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, UUID.fromString(token.getSubject()))).isNull();
        var cookie = result.getResponse().getCookie(cookies.refreshName());
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getMaxAge()).isEqualTo(604800);
        assertThat(jdbc.queryForObject("SELECT credential_hash FROM refresh_tokens", String.class)).hasSize(64).isNotEqualTo(cookie.getValue());
        assertThat(result.getResponse().getContentAsString()).doesNotContain(cookie.getValue(), "credentialHash", "password");
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"nickname\":\"Valid name\",\"playerId\":\"foreign\"}", "{\"nickname\":\"Valid name\",\"avatarCode\":\"1\"}", "{}"})
    void rejectsIdentitySelectorsAndBadBindingOrValidationWithoutWrites(String input) throws Exception {
        var before = snapshot();
        mvc.perform(authPost("/api/auth/guest", input)).andExpect(status().isBadRequest());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void csrfProtectsCreation() throws Exception {
        var before = snapshot();
        mvc.perform(post("/api/auth/guest").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void guestQuotaRunsBeforeCsrfAndParsing() throws Exception {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(List.of(0L, 0L, 60000L));
        var before = snapshot();
        mvc.perform(post("/api/auth/guest").contentType(MediaType.APPLICATION_JSON).content("bad-json"))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error.errorCode").value("RATE_LIMITED"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void signingFailureRollsBackPlayerFamilyAndHashAndPreservesCookies() throws Exception {
        doThrow(new AppException(ErrorCode.INTERNAL_ERROR)).when(accessTokens).issue(any(), any());
        var before = snapshot();
        var result = mvc.perform(authPost("/api/auth/guest", "{\"nickname\":\"New guest\"}"))
                .andExpect(status().isInternalServerError()).andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }
}

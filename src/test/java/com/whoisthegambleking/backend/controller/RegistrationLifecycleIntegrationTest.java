package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class RegistrationLifecycleIntegrationTest extends AuthenticationHttpSupport {
    private String upgradeBody() { return json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD)); }

    @Test void upgradeAfterGuestRotationPreservesProfileAndRetiresAllGuestCredentials() throws Exception {
        var guest = guest(); String id = data(guest).get("player").get("playerId").asString();
        mvc.perform(patch("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(guest))
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"Preserved name\",\"avatarCode\":\"AVATAR_03\"}"))
                .andExpect(status().isOk());
        var rotated = mvc.perform(authPost("/api/auth/refresh", "").cookie(guest.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isOk()).andReturn();
        var upgraded = mvc.perform(upgradeVerification(rotated, upgradeBody()))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(upgraded).get("player").get("playerId").asString()).isEqualTo(id);
        assertThat(data(upgraded).get("player").get("nickname").asString()).isEqualTo("Preserved name");
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isForbidden());
        mvc.perform(authPost("/api/auth/refresh", "").cookie(rotated.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(upgraded)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.playerId").value(id));
        mvc.perform(authPost("/api/auth/logout-all", "").header(HttpHeaders.AUTHORIZATION, bearer(upgraded))).andExpect(status().isOk());
        mvc.perform(authPost("/api/auth/refresh", "").cookie(upgraded.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
    }

    @Test void overlappingUpgradeAndRefreshCannotLeaveAnActiveGuestFamily() throws Exception {
        var guest = guest(); var player = UUID.fromString(data(guest).get("player").get("playerId").asString());
        var upgrade = upgradeVerification(guest, upgradeBody());
        var refresh = authPost("/api/auth/refresh", "").cookie(guest.getResponse().getCookie(cookies.refreshName()));
        List<MvcResult> results = contend(player, List.of(() -> mvc.perform(upgrade).andReturn(), () -> mvc.perform(refresh).andReturn()));
        assertThat(results.get(0).getResponse().getStatus()).isEqualTo(200);
        assertThat(results.get(1).getResponse().getStatus()).isIn(200, 401);
        assertThat(jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, player)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE principal_type='GUEST' AND revoked_at IS NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);
        if (results.get(1).getResponse().getStatus() == 200) {
            mvc.perform(authPost("/api/auth/refresh", "").cookie(results.get(1).getResponse().getCookie(cookies.refreshName())))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(results.get(1))))
                    .andExpect(status().isForbidden());
        }
    }

    @Test void overlappingUpgradeAndLogoutRespectTheFirstCommittedIdentityState() throws Exception {
        var guest = guest(); var player = UUID.fromString(data(guest).get("player").get("playerId").asString());
        var upgrade = upgradeVerification(guest, upgradeBody());
        var logout = authPost("/api/auth/logout", "").header(HttpHeaders.AUTHORIZATION, bearer(guest));
        List<MvcResult> results = contend(player, List.of(() -> mvc.perform(upgrade).andReturn(), () -> mvc.perform(logout).andReturn()));
        int upgraded = results.get(0).getResponse().getStatus(); int loggedOut = results.get(1).getResponse().getStatus();
        assertThat(List.of(upgraded, loggedOut)).contains(200);
        if (upgraded == 200) assertThat(loggedOut).isEqualTo(403);
        else { assertThat(upgraded).isEqualTo(401); assertThat(loggedOut).isEqualTo(200); }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE principal_type='GUEST' AND revoked_at IS NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(upgraded == 200 ? 1 : 0);
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class GuestProfileLifecycleIntegrationTest extends AuthenticationHttpSupport {
    @Test void guestProfileSurvivesReloadRotationAndLogoutWithStableIdentity() throws Exception {
        var created = guest(); String id = data(created).get("player").get("playerId").asString();
        mvc.perform(patch("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(created))
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"Preserved name\",\"avatarCode\":\"AVATAR_03\"}"))
                .andExpect(status().isOk());
        var rotated = mvc.perform(authPost("/api/auth/refresh", "").cookie(created.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(rotated)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.playerId").value(id))
                .andExpect(jsonPath("$.data.nickname").value("Preserved name"));
        mvc.perform(authPost("/api/auth/logout", "").header(HttpHeaders.AUTHORIZATION, bearer(rotated))).andExpect(status().isOk());
        mvc.perform(authPost("/api/auth/refresh", "").cookie(rotated.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT nickname FROM players WHERE id=?", String.class, UUID.fromString(id)))
                .isEqualTo("Preserved name");
    }

    @Test void simultaneousProfileChangesHaveOneCommittedWinnerWithoutMixedFields() throws Exception {
        var created = guest(); var player = UUID.fromString(data(created).get("player").get("playerId").asString());
        var first = patch("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(created))
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"First name\",\"avatarCode\":\"AVATAR_02\"}");
        var second = patch("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(created))
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"Second name\",\"avatarCode\":\"AVATAR_03\"}");
        List<MvcResult> results = contend(player, List.of(() -> mvc.perform(first).andReturn(), () -> mvc.perform(second).andReturn()));
        assertThat(results.stream().map(r -> r.getResponse().getStatus())).containsExactlyInAnyOrder(200, 409);
        var winner = results.stream().filter(r -> r.getResponse().getStatus() == 200).findFirst().orElseThrow();
        var stored = jdbc.queryForMap("SELECT nickname, avatar_code, revision FROM players WHERE id=?", player);
        assertThat(stored.get("NICKNAME")).isEqualTo(data(winner).get("nickname").asString());
        assertThat(stored.get("AVATAR_CODE")).isEqualTo(data(winner).get("avatarCode").asString());
        assertThat(stored.get("REVISION")).isEqualTo(1L);
    }
}

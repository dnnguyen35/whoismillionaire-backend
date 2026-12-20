package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.dataformat.yaml.YAMLMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Starter wiring/security boundary only; full domain documentation belongs to later F41 checkpoints. */
class OpenApiAccessIntegrationTest extends AuthenticationHttpSupport {
    private String bearer(AccountRole role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var account = new Account(role.name().toLowerCase(java.util.Locale.ROOT) + "@openapi.test", "fixture-hash", role, NOW);
            entities.persist(account);
            var player = new Player("Docs " + role, AvatarCode.AVATAR_01, NOW);
            player.linkAccount(account, NOW); entities.persist(player);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return "Bearer " + accessTokens.issue(player, family).value();
        });
    }

    @Test void actualStarterServesRawJsonAndEquivalentYamlThroughExistingJackson3ConvertersWithoutDatabaseWrites() throws Exception {
        var before = snapshot(); clearInvocations(redis);
        var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)).andReturn();
        var spec = body(response);
        assertThat(spec.get("openapi").asString()).isEqualTo("3.1.0");
        assertThat(spec.has("data")).isFalse(); assertThat(spec.get("paths").size()).isPositive();
        assertThat(spec.get("paths").has("/api/admin/statistics")).isTrue();
        assertThat(spec.get("paths").has("/api/game-sessions/{sessionId}/answers")).isTrue();
        assertThat(spec.get("paths").has("/api/auth/refresh")).isTrue();
        assertThat(spec.get("paths").propertyNames()).allMatch(path -> path.startsWith("/api/"));
        assertThat(response.getResponse().getCookies()).isEmpty(); assertThat(response.getRequest().getSession(false)).isNull();
        var yaml = mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk()).andReturn();
        var parsed = YAMLMapper.builder().build().readTree(yaml.getResponse().getContentAsByteArray());
        assertThat(parsed.get("openapi")).isEqualTo(spec.get("openapi"));
        assertThat(parsed.get("paths")).isEqualTo(spec.get("paths"));
        assertThat(parsed.get("components")).isEqualTo(spec.get("components"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @Test void localSwaggerEntryConfigIndexAndAssetsAreActuallyServedWithoutExternalPetstoreOrPersistentAuthorization() throws Exception {
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, "/swagger-ui/index.html"));
        var page = mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk()).andReturn();
        assertThat(page.getResponse().getContentAsString()).contains("swagger-ui", "swagger-initializer.js");
        mvc.perform(get("/swagger-ui/swagger-ui.css")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/swagger-ui-bundle.js")).andExpect(status().isOk());
        var initializer = mvc.perform(get("/swagger-ui/swagger-initializer.js")).andExpect(status().isOk()).andReturn();
        assertThat(initializer.getResponse().getContentAsString()).doesNotContain("https://petstore.swagger.io");
        var config = mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk()).andReturn();
        var value = body(config);
        assertThat(value.get("url").asString()).isEqualTo("/v3/api-docs");
        assertThat(value.path("persistAuthorization").asBoolean(false)).isFalse();
        assertThat(value.path("validatorUrl").asString("")).isEmpty();
        assertThat(config.getResponse().getCookies()).isEmpty(); assertThat(config.getRequest().getSession(false)).isNull();
    }

    @Test void documentationAllowlistDoesNotOpenOtherPathsMethodsOrApplicationRoleGates() throws Exception {
        for (String path : List.of("/v3/api-docs/private", "/webjars/swagger-ui/index.html", "/swagger-ui-other", "/api/players/me", "/api/admin/statistics")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/v3/api-docs")).andExpect(status().isUnauthorized());
        var player = bearer(AccountRole.PLAYER); var admin = bearer(AccountRole.ADMIN);
        mvc.perform(get("/api/admin/statistics").header(HttpHeaders.AUTHORIZATION, player)).andExpect(status().isForbidden());
        var allowed = mvc.perform(get("/api/admin/statistics").header(HttpHeaders.AUTHORIZATION, admin)).andExpect(status().isOk()).andReturn();
        assertThat(data(allowed).get("mode").asString()).isEqualTo("CHALLENGE");
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, player)).andExpect(status().isOk());
        mvc.perform(get("/api/question-categories")).andExpect(status().isOk());
    }

    @Test void swaggerAvailabilityDoesNotBypassUnsafeAuthenticationCsrf() throws Exception {
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        var denied = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{}" )).andExpect(status().isForbidden()).andReturn();
        assertThat(body(denied).get("error").get("errorCode").asString()).isEqualTo("INVALID_CSRF_TOKEN");
        mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk());
    }

    @Test void documentationNeverConsumesQuotaOrRequiresLiveRedisEvenDuringFailure() throws Exception {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("fixture"));
        clearInvocations(redis); var before = snapshot();
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
    }
}

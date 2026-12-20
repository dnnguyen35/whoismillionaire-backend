package com.whoisthegambleking.backend.controller;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminGameRuleAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String ROOT = "/api/admin/game-rules";
    private static final String ACTIVATION = ROOT + "/activations/CHALLENGE";
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private GameRuleVersionService versions;

    private MvcResult admin() throws Exception {
        bootstrap.bootstrap("root@example.test", PASSWORD, "Administrator");
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "root@example.test", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
    }
    private GameRuleRequest definition() {
        return new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30), new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(1, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true), new GameRuleRequest.Level(500L, false)),
                10, 86400, true, true, true);
    }
    private MvcResult create(MvcResult actor) throws Exception {
        return mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(definition())))
                .andExpect(status().isCreated()).andReturn();
    }
    private String activationBody(UUID id, long revision) {
        return json.writeValueAsString(Map.of("ruleSetId", id, "expectedRevision", revision));
    }

    @Test void createDetailListAndExplicitActivationReturnOnlyDtoContractsAndSafeAudits() throws Exception {
        var actor = admin(); var before = snapshot();
        var initial = mvc.perform(get(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(initial).get("ruleSetId").isNull()).isTrue();
        assertThat(data(initial).get("activatedAt").isNull()).isTrue();
        assertThat(data(initial).get("revision").asLong()).isZero();
        assertThat(snapshot()).isEqualTo(before);
        var created = create(actor); UUID id = UUID.fromString(data(created).get("ruleSetId").asString());
        assertThat(data(created).propertyNames()).containsExactly("ruleSetId");
        assertThat(body(created).get("error").isNull()).isTrue();
        assertThat(body(created).get("traceId").asString()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_rule_activations", UUID.class)).isNull();
        var detail = mvc.perform(get(ROOT + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(detail).propertyNames()).containsExactlyInAnyOrder("ruleSetId", "createdAt", "questionCount", "presentationSeconds",
                "inactivitySeconds", "timedAllowed", "untimedAllowed", "defaultTimerEnabled", "tiers", "levels", "maxPerSubcategory");
        assertThat(data(detail).get("questionCount").asInt()).isEqualTo(3);
        assertThat(data(detail).get("maxPerSubcategory").asInt()).isEqualTo(2);
        assertThat(data(detail).get("tiers").get(0).propertyNames()).containsExactlyInAnyOrder("tier", "questionCount", "answerSeconds");
        assertThat(data(detail).get("levels").get(0).propertyNames()).containsExactlyInAnyOrder("questionNumber", "score", "guaranteed");
        assertThat(data(detail).get("tiers").get(2).get("answerSeconds").asInt()).isEqualTo(60);
        assertThat(data(detail).get("levels").get(1).get("guaranteed").asBoolean()).isTrue();
        var listing = mvc.perform(get(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor))).andExpect(status().isOk()).andReturn();
        assertThat(data(listing).get("content").get(0).propertyNames()).containsExactlyInAnyOrder(
                "ruleSetId", "createdAt", "questionCount", "timedAllowed", "untimedAllowed", "defaultTimerEnabled", "maxPerSubcategory");
        var activated = mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(activationBody(id, 0))).andExpect(status().isOk()).andReturn();
        assertThat(data(activated).propertyNames()).containsExactlyInAnyOrder("mode", "ruleSetId", "revision", "activatedAt");
        assertThat(data(activated).get("revision").asLong()).isEqualTo(1);
        assertThat(data(activated).get("ruleSetId").asString()).isEqualTo(id.toString());
        var readBack = mvc.perform(get(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor))).andExpect(status().isOk()).andReturn();
        assertThat(data(readBack)).isEqualTo(data(activated));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='GAME_RULE_CREATED'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='GAME_RULE_ACTIVATED'", Integer.class)).isEqualTo(1);
    }

    @Test void listingUsesStableIdTieBreakAndBoundedPagesWithoutLoadingDetailsIntoSummary() throws Exception {
        var actor = admin();
        var expected = List.of(versions.create(definition()), versions.create(definition()), versions.create(definition()))
                .stream().sorted(Comparator.reverseOrder()).map(UUID::toString).toList();
        var first = mvc.perform(get(ROOT).queryParam("page", "0").queryParam("size", "2").header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(first).get("totalElements").asLong()).isEqualTo(3);
        assertThat(data(first).get("totalPages").asInt()).isEqualTo(2);
        assertThat(data(first).get("content").get(0).get("ruleSetId").asString()).isEqualTo(expected.get(0));
        assertThat(data(first).get("content").get(1).get("ruleSetId").asString()).isEqualTo(expected.get(1));
        mvc.perform(get(ROOT).queryParam("page", "1").queryParam("size", "2").header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].ruleSetId").value(expected.get(2)))
                .andExpect(jsonPath("$.data.content.length()").value(1));
        mvc.perform(get(ROOT).queryParam("page", "2").queryParam("size", "2").header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content.length()").value(0));
    }

    @Test void inconsistentRuleInputReturnsFieldValidationAndWritesNothing() throws Exception {
        var actor = admin(); var before = snapshot(); var valid = definition();
        var invalid = new GameRuleRequest(valid.tiers(), List.of(valid.levels().getFirst()), 10, 86400, true, true, true);
        mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(invalid))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.details[0].field").value("tiers"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void missingReadOrActivationTargetReturns404WithoutAudit() throws Exception {
        var actor = admin(); var before = snapshot(); var missing = UuidCreator.getTimeOrderedEpoch(NOW);
        mvc.perform(get(ROOT + "/" + missing).header(HttpHeaders.AUTHORIZATION, bearer(actor))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.errorCode").value("GAME_RULE_NOT_FOUND"));
        mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(activationBody(missing, 0))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.errorCode").value("GAME_RULE_NOT_FOUND"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void staleActivationReturns409AndCurrentRevisionReplayIsANoOp() throws Exception {
        var actor = admin(); var id = versions.create(definition());
        mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(activationBody(id, 0))).andExpect(status().isOk()); var before = snapshot();
        mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(activationBody(id, 0))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.errorCode").value("CONCURRENT_MODIFICATION"));
        mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(activationBody(id, 1))).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "null"})
    void expectedRevisionIsRequiredAndNeverDefaultsToZero(String kind) throws Exception {
        var actor = admin(); var id = versions.create(definition()); var before = snapshot();
        String input = "{\"ruleSetId\":\"" + id + "\"" + (kind.equals("null") ? ",\"expectedRevision\":null}" : "}");
        mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("VALIDATION_ERROR"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"string", "fraction", "unknown", "duplicate"})
    void activationBodyRejectsCoercionAndAmbiguousRevisionSelectors(String kind) throws Exception {
        var actor = admin(); var id = versions.create(definition()); var before = snapshot(); String input = activationBody(id, 0);
        input = switch (kind) {
            case "string" -> input.replace("\"expectedRevision\":0", "\"expectedRevision\":\"0\"");
            case "fraction" -> input.replace("\"expectedRevision\":0", "\"expectedRevision\":0.5");
            case "unknown" -> input.substring(0, input.length() - 1) + ",\"revision\":0}";
            case "duplicate" -> input.substring(0, input.length() - 1) + ",\"expectedRevision\":1}";
            default -> throw new AssertionError(kind);
        };
        mvc.perform(put(ACTIVATION).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("INVALID_REQUEST"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"integer-string", "fraction", "boolean-string", "unknown-nested", "duplicate", "trailing"})
    void createBodyIsStrictIncludingNestedRules(String kind) throws Exception {
        var actor = admin(); var before = snapshot(); String input = json.writeValueAsString(definition());
        input = switch (kind) {
            case "integer-string" -> input.replace("\"presentationSeconds\":10", "\"presentationSeconds\":\"10\"");
            case "fraction" -> input.replace("\"score\":100", "\"score\":100.5");
            case "boolean-string" -> input.replace("\"timedAllowed\":true", "\"timedAllowed\":\"true\"");
            case "unknown-nested" -> input.replace("\"score\":100", "\"unexpected\":1,\"score\":100");
            case "duplicate" -> input.substring(0, input.length() - 1) + ",\"presentationSeconds\":20}";
            case "trailing" -> input + "{}";
            default -> throw new AssertionError(kind);
        };
        mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("INVALID_REQUEST"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"anonymous", "player", "guest"})
    void everyRuleEndpointRequiresAdmin(String kind) throws Exception {
        String token = switch (kind) { case "player" -> bearer(register()); case "guest" -> bearer(guest()); default -> null; };
        var id = versions.create(definition()); var before = snapshot();
        var requests = List.of(get(ROOT), get(ROOT + "/" + id), get(ACTIVATION),
                post(ROOT).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(definition())),
                put(ACTIVATION).contentType(MediaType.APPLICATION_JSON).content(activationBody(id, 0)));
        for (var request : requests) {
            if (token != null) request.header(HttpHeaders.AUTHORIZATION, token);
            mvc.perform(request).andExpect(status().is(kind.equals("anonymous") ? 401 : 403));
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void refreshCookieAloneDoesNotAuthenticateAdminReadOrWrite() throws Exception {
        var actor = admin(); var before = snapshot();
        mvc.perform(get(ROOT).cookie(actor.getResponse().getCookie(cookies.refreshName()))).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT).cookie(actor.getResponse().getCookie(cookies.refreshName())).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(definition()))).andExpect(status().isUnauthorized());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void lockedAdminWithOldJwtCannotReadCreateOrActivateRules() throws Exception {
        var actor = admin(); var id = versions.create(definition());
        jdbc.update("UPDATE accounts SET status='LOCKED' WHERE email='root@example.test'"); var before = snapshot();
        var requests = List.of(get(ROOT), get(ROOT + "/" + id), get(ACTIVATION),
                post(ROOT).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(definition())),
                put(ACTIVATION).contentType(MediaType.APPLICATION_JSON).content(activationBody(id, 0)));
        for (var request : requests) mvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(actor))).andExpect(status().isForbidden());
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"size", "page", "mode", "uuid"})
    void boundedPaginationAndTypedPathParametersFailSafely(String kind) throws Exception {
        var actor = admin(); var before = snapshot();
        var request = switch (kind) {
            case "size" -> get(ROOT).queryParam("size", "101");
            case "page" -> get(ROOT).queryParam("page", "10001");
            case "mode" -> get(ROOT + "/activations/PRACTICE");
            case "uuid" -> get(ROOT + "/not-a-uuid");
            default -> throw new AssertionError(kind);
        };
        mvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(actor))).andExpect(status().isBadRequest());
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"PUT", "DELETE"})
    void immutableVersionsHaveNoUpdateOrDeleteEndpoint(String method) throws Exception {
        var actor = admin(); var id = versions.create(definition()); var before = snapshot();
        mvc.perform(request(HttpMethod.valueOf(method), ROOT + "/" + id).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isMethodNotAllowed()).andExpect(header().string(HttpHeaders.ALLOW, org.hamcrest.Matchers.containsString("GET")))
                .andExpect(jsonPath("$.error.errorCode").value("METHOD_NOT_ALLOWED"));
        assertThat(snapshot()).isEqualTo(before);
    }
    @Test void omittedLegacyFieldDefaultsToTwoAndExplicitCapCreatesANewImmutableVersion() throws Exception {
        var actor = admin(); var old = definition();
        var legacyBody = Map.of("tiers", old.tiers(), "levels", old.levels(), "presentationSeconds", old.presentationSeconds(),
                "inactivitySeconds", old.inactivitySeconds(), "timedAllowed", old.timedAllowed(), "untimedAllowed", old.untimedAllowed(),
                "defaultTimerEnabled", old.defaultTimerEnabled());
        var legacy = mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(legacyBody))).andExpect(status().isCreated()).andReturn();
        String originalId = data(legacy).get("ruleSetId").asString();
        var original = mvc.perform(get(ROOT + "/" + originalId).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.maxPerSubcategory").value(2)).andReturn();
        var changed = new GameRuleRequest(old.tiers(), old.levels(), 10, 86400, true, true, true, 1);
        var created = mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(changed))).andExpect(status().isCreated()).andReturn();
        String changedId = data(created).get("ruleSetId").asString();
        assertThat(changedId).isNotEqualTo(originalId);
        mvc.perform(get(ROOT + "/" + changedId).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.maxPerSubcategory").value(1));
        var reloaded = mvc.perform(get(ROOT + "/" + originalId).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(reloaded)).isEqualTo(data(original));
        var listing = mvc.perform(get(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor))).andExpect(status().isOk()).andReturn();
        assertThat(data(listing).get("content").size()).isEqualTo(2);
        for (int index = 0; index < 2; index++) {
            var row = data(listing).get("content").get(index);
            assertThat(row.get("maxPerSubcategory").asInt()).isEqualTo(row.get("ruleSetId").asString().equals(originalId) ? 2 : 1);
        }
        assertThat(jdbc.queryForList("SELECT max_per_subcategory FROM game_rule_sets ORDER BY max_per_subcategory", Integer.class))
                .containsExactly(1, 2);
    }

    @Test void invalidSubcategoryCapIsAFieldValidationErrorWithNoWrites() throws Exception {
        var actor = admin(); var before = snapshot(); var input = definition();
        var invalid = new GameRuleRequest(input.tiers(), input.levels(), 10, 86400, true, true, true, 0);
        mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(invalid))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.details[0].field").value("maxPerSubcategory"));
        assertThat(snapshot()).isEqualTo(before);
    }

}

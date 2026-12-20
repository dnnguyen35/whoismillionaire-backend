package com.whoisthegambleking.backend.controller;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Presentation transport/security contracts; policy and concurrency remain service tests. */
class GamePresentationAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String PATH = "/api/game-sessions";
    private static final UUID REQUEST = new UUID(0, 1);
    @Autowired private GameRuleVersionService versions;
    private final List<UUID> playerIds = new ArrayList<>();
    private final List<Long> questionIds = new ArrayList<>();
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private UUID ruleId;
    private long category;
    private long subcategory;

    private record Actor(UUID playerId, UUID accountId, UUID familyId, String authorization) {}

    private Actor actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            boolean guest = role.equals("GUEST");
            var player = new Player("HTTP " + role, AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (!guest) {
                account = new Account(role.toLowerCase(java.util.Locale.ROOT) + "@example.test", "fixture-hash", AccountRole.valueOf(role), NOW);
                entities.persist(account); player.linkAccount(account, NOW);
            }
            entities.persist(player); playerIds.add(player.getId());
            var family = new AuthSession(player, guest ? PrincipalType.GUEST : PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), account == null ? null : account.getId(), family.getId(),
                    "Bearer " + accessTokens.issue(player, family).value());
        });
    }

    private UUID activate(boolean defaultTimer, int count) {
        UUID id = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(count - 1, 45), new GameRuleRequest.Tier(0, 60)),
                IntStream.rangeClosed(1, count).mapToObj(number -> new GameRuleRequest.Level(number * 100L, false)).toList(),
                10, 86400, true, true, defaultTimer));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", id, timestamp);
        return id;
    }

    @BeforeEach void committedCatalogAndRule() {
        ruleId = activate(true, 2);
        jdbc.update("INSERT INTO categories(code) VALUES ('F23_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F23_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F23_HTTP_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A','Private explanation',?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : 4, category, subcategory, tier == 1 ? "Current question" : "Future question hidden",
                    "presentation_http_" + tier, "a".repeat(64), timestamp);
        }
    }

    @AfterEach void removeOnlyOwnedGameAndCatalogFixtures() {
        for (UUID player : playerIds) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE player_id=?", player);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_sessions WHERE player_id=?", player);
        }
        for (long question : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private String command(UUID requestId, int number) {
        return "{\"requestId\":\"" + requestId + "\",\"questionNumber\":" + number + "}";
    }

    private MockHttpServletRequestBuilder postCommand(Actor actor, UUID game, String action, UUID requestId, int number) {
        return post(PATH + "/" + game + "/" + action).header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(command(requestId, number));
    }

    private MockHttpServletRequestBuilder current(Actor actor, UUID game) {
        return get(PATH + "/" + game + "/current-question").header(HttpHeaders.AUTHORIZATION, actor.authorization());
    }

    private UUID create(Actor actor, boolean timed) throws Exception {
        var result = mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + UUID.randomUUID() + "\",\"timerEnabled\":" + timed + "}"))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(data(result).get("sessionId").asString());
    }

    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID")).isNotBlank();
    }

    private void safe(MvcResult result, UUID game, boolean timed, String phase) throws Exception {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        var value = data(result);
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("sessionId", "ruleSetId", "timerEnabled", "phase", "questionNumber",
                "presentedAt", "presentationExpiresAt", "answerStartedAt", "expiresAt", "question", "fiftyFifty", "audience", "phoneFriend", "expertPanel");
        assertThat(value.get("sessionId").asString()).isEqualTo(game.toString());
        assertThat(value.get("ruleSetId").asString()).isEqualTo(ruleId.toString());
        assertThat(value.get("timerEnabled").asBoolean()).isEqualTo(timed);
        assertThat(value.get("phase").asString()).isEqualTo(phase);
        if (phase.equals("CREATED")) {
            for (String field : List.of("questionNumber", "question", "presentedAt", "presentationExpiresAt", "answerStartedAt", "expiresAt")) {
                assertThat(value.get(field).isNull()).as(field).isTrue();
            }
        } else {
            assertThat(value.get("questionNumber").asInt()).isEqualTo(1);
            assertThat(value.get("question").propertyNames()).containsExactlyInAnyOrder("questionText", "optionA", "optionB", "optionC", "optionD");
            assertThat(value.get("question").get("questionText").asString()).isEqualTo("Current question");
            assertThat(value.get("question").get("optionB").asString()).isEqualTo("B");
        }
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Future question hidden", "Private explanation", "correctAnswer",
                "questionVersionId", "password", "fixture-hash", "accountId", "authSessionId");
    }

    private void failure(MvcResult result, String code) {
        envelope(result);
        assertThat(body(result).get("data").isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void signedPrincipalUsesOwnedLifecycleWithSafeResultsAndOriginalReplay(String role) throws Exception {
        var actor = actor(role); boolean timed = !role.equals("PLAYER"); UUID game = create(actor, timed);
        var before = snapshot();
        var created = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        safe(created, game, timed, "CREATED"); assertThat(snapshot()).isEqualTo(before);
        var opened = mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isOk()).andReturn();
        safe(opened, game, timed, "PRESENTING");
        assertThat(data(opened).get("presentedAt").asString()).isEqualTo(NOW.toString());
        assertThat(data(opened).get("presentationExpiresAt").asString()).isEqualTo(NOW.plusSeconds(10).toString());
        assertThat(data(opened).get("expiresAt").isNull()).isTrue();
        var reading = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        sameReceiptFieldsWithUnusedCurrentMetadata(reading, opened);
        UUID startId = new UUID(0, 2);
        var started = mvc.perform(postCommand(actor, game, "start-answering", startId, 1)).andExpect(status().isOk()).andReturn();
        safe(started, game, timed, "QUESTION_ACTIVE");
        assertThat(data(started).get("answerStartedAt").asString()).isEqualTo(NOW.toString());
        if (timed) assertThat(data(started).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(30).toString());
        else assertThat(data(started).get("expiresAt").isNull()).isTrue();
        before = snapshot();
        var replay = mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isOk()).andReturn();
        assertThat(data(replay)).isEqualTo(data(opened));
        var startReplay = mvc.perform(postCommand(actor, game, "start-answering", startId, 1)).andExpect(status().isOk()).andReturn();
        assertThat(data(startReplay)).isEqualTo(data(started));
        var reloaded = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        sameReceiptFieldsWithUnusedCurrentMetadata(reloaded, started);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game)).isEqualTo(2);
    }

    private void sameReceiptFieldsWithUnusedCurrentMetadata(MvcResult current, MvcResult receipt) {
        assertThat(data(receipt).get("fiftyFifty").isNull()).isTrue();
        assertThat(data(current).get("fiftyFifty").get("used").asBoolean()).isFalse();
        assertThat(data(current).get("fiftyFifty").get("eliminatedOptions").isEmpty()).isTrue();
        assertThat(data(receipt).get("audience").isNull()).isTrue();
        assertThat(data(current).get("audience").get("used").asBoolean()).isFalse();
        assertThat(data(current).get("audience").get("percentages").isEmpty()).isTrue();
        assertThat(data(receipt).get("phoneFriend").isNull()).isTrue();
        assertThat(data(current).get("phoneFriend").get("used").asBoolean()).isFalse();
        assertThat(data(current).get("phoneFriend").get("suggestion").isNull()).isTrue();
        assertThat(data(receipt).get("expertPanel").isNull()).isTrue();
        assertThat(data(current).get("expertPanel").get("used").asBoolean()).isFalse();
        assertThat(data(current).get("expertPanel").get("panel").isNull()).isTrue();
        for (String field : data(receipt).propertyNames()) {
            if (!List.of("fiftyFifty", "audience", "phoneFriend", "expertPanel").contains(field)) {
                assertThat(data(current).get(field)).as(field).isEqualTo(data(receipt).get(field));
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void lateGetReconcilesPersistedWindowOnceAndNeverMovesTheSavedDeadline(boolean timed) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, timed);
        // Backdated persisted fixture avoids sleeping/changing the shared Clock or Spring context.
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='PRESENTING',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,revision=revision+1 WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(60), timestamp.minusSeconds(50), game);
        var result = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        safe(result, game, timed, timed ? "FINISHED" : "QUESTION_ACTIVE");
        assertThat(data(result).get("answerStartedAt").asString()).isEqualTo(NOW.minusSeconds(50).toString());
        if (timed) assertThat(data(result).get("expiresAt").asString()).isEqualTo(NOW.minusSeconds(20).toString());
        else assertThat(data(result).get("expiresAt").isNull()).isTrue();
        var before = snapshot();
        var again = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(again)).isEqualTo(data(result)); assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game)).isZero();
    }

    @ParameterizedTest @ValueSource(strings = {"open-question", "current-question", "start-answering"})
    void eachRouteRequiresAuthentication(String action) throws Exception {
        var request = action.equals("current-question") ? get(PATH + "/" + UUID.randomUUID() + "/" + action)
                : post(PATH + "/" + UUID.randomUUID() + "/" + action).contentType(MediaType.APPLICATION_JSON).content(command(REQUEST, 1));
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isUnauthorized()).andReturn();
        failure(result, "UNAUTHENTICATED"); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"open-question", "current-question", "start-answering"})
    void eachRouteHidesForeignGamesWithoutReadingOrWritingTheirReceipts(String action) throws Exception {
        var owner = actor("GUEST"); var foreign = actor("PLAYER"); UUID game = create(owner, true);
        mvc.perform(postCommand(owner, game, "open-question", REQUEST, 1)).andExpect(status().isOk());
        var before = snapshot();
        var request = action.equals("current-question") ? current(foreign, game) : postCommand(foreign, game, action, REQUEST, 1);
        var result = mvc.perform(request).andExpect(status().isNotFound()).andReturn();
        failure(result, "GAME_SESSION_NOT_FOUND"); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"missing-request", "null-number", "out-of-range", "string-number", "fractional-number",
            "unknown-clock", "duplicate", "trailing", "malformed-id"})
    void strictCommandPayloadRejectsAmbiguityClientTimesAndInvalidNumbers(String scenario) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        String base = "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":";
        String content = switch (scenario) {
            case "missing-request" -> "{\"questionNumber\":1}";
            case "null-number" -> base + "null}";
            case "out-of-range" -> base + "101}";
            case "string-number" -> base + "\"1\"}";
            case "fractional-number" -> base + "1.5}";
            case "unknown-clock" -> base + "1,\"expiresAt\":\"2099-01-01T00:00:00Z\"}";
            case "duplicate" -> base + "1,\"questionNumber\":2}";
            case "trailing" -> base + "1} {}";
            case "malformed-id" -> "{\"requestId\":\"bad-id\",\"questionNumber\":1}";
            default -> throw new AssertionError(scenario);
        };
        var before = snapshot();
        var result = mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1).content(content))
                .andExpect(status().isBadRequest()).andReturn();
        boolean validation = List.of("missing-request", "null-number", "out-of-range").contains(scenario);
        failure(result, validation ? "VALIDATION_ERROR" : "INVALID_REQUEST");
        if (validation) assertThat(body(result).get("error").get("details").get(0).get("field").asString())
                .isEqualTo(scenario.equals("missing-request") ? "requestId" : "questionNumber");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void malformedPathAndMissingOwnedGameHaveStableErrors() throws Exception {
        var actor = actor("GUEST"); var before = snapshot();
        failure(mvc.perform(get(PATH + "/not-a-uuid/current-question").header(HttpHeaders.AUTHORIZATION, actor.authorization()))
                .andExpect(status().isBadRequest()).andReturn(), "INVALID_REQUEST");
        failure(mvc.perform(current(actor, UUID.randomUUID())).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"start-before-open", "future-question"})
    void wrongPhaseOrFutureQuestionIsConflictWithoutDisclosure(String scenario) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); var before = snapshot();
        String action = scenario.equals("start-before-open") ? "start-answering" : "open-question";
        var result = mvc.perform(postCommand(actor, game, action, REQUEST, scenario.equals("future-question") ? 2 : 1))
                .andExpect(status().isConflict()).andReturn();
        failure(result, "GAME_SESSION_STATE_CONFLICT"); assertThat(snapshot()).isEqualTo(before);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Current question", "Future question hidden");
    }

    @ParameterizedTest @ValueSource(strings = {"action", "question"})
    void reusedRequestWithDifferentPayloadIsConflict(String changed) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isOk());
        var before = snapshot();
        var result = mvc.perform(postCommand(actor, game, changed.equals("action") ? "start-answering" : "open-question", REQUEST,
                changed.equals("question") ? 2 : 1)).andExpect(status().isConflict()).andReturn();
        failure(result, "REQUEST_ID_CONFLICT"); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked-account"})
    void oldSignedBearerCannotReadOrReplayAfterPersistedEligibilityChanges(String scenario) throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false);
        mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isOk());
        if (scenario.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        var before = snapshot();
        int status = scenario.equals("revoked") ? 401 : 403;
        String code = scenario.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN";
        failure(mvc.perform(current(actor, game)).andExpect(status().is(status)).andReturn(), code);
        failure(mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().is(status)).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void cookieOnlyGetAndInvalidBearerPostCannotAuthenticate() throws Exception {
        var before = snapshot(); UUID game = UUID.randomUUID();
        failure(mvc.perform(get(PATH + "/" + game + "/current-question").cookie(new Cookie(cookies.refreshName(), "fixture-cookie")))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(post(PATH + "/" + game + "/start-answering").header(HttpHeaders.AUTHORIZATION, "Bearer invalid-fixture")
                .contentType(MediaType.APPLICATION_JSON).content(command(REQUEST, 1))).andExpect(status().isUnauthorized()).andReturn(), "INVALID_TOKEN");
        assertThat(snapshot()).isEqualTo(before);
    }
}

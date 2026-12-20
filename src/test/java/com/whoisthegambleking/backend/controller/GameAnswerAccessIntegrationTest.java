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

/** Signed-JWT HTTP contracts and confidentiality; policy/races remain service tests. */
class GameAnswerAccessIntegrationTest extends AuthenticationHttpSupport {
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
                IntStream.rangeClosed(1, count).mapToObj(number -> new GameRuleRequest.Level(number * 100L, number == 1)).toList(),
                10, 86400, true, true, defaultTimer));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", id, timestamp);
        return id;
    }

    @BeforeEach void committedCatalogAndRule() {
        ruleId = activate(true, 2);
        jdbc.update("INSERT INTO categories(code) VALUES ('F24_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F24_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F24_5_HTTP_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A',?,?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : 4, category, subcategory, tier == 1 ? "Current question" : "Future question hidden",
                    "Private explanation " + tier, "answer_http_" + tier, "a".repeat(64), timestamp);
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

    private MockHttpServletRequestBuilder answer(Actor actor, UUID game, UUID request, int number, String option) {
        return post(PATH + "/" + game + "/answers").header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + request
                        + "\",\"questionNumber\":" + number + ",\"selectedOption\":\"" + option + "\"}");
    }

    private MockHttpServletRequestBuilder result(Actor actor, UUID game, int number) {
        return get(PATH + "/" + game + "/answers/" + number).header(HttpHeaders.AUTHORIZATION, actor.authorization());
    }

    private void openAndStart(Actor actor, UUID game, int number) throws Exception {
        mvc.perform(postCommand(actor, game, "open-question", UUID.randomUUID(), number)).andExpect(status().isOk());
        mvc.perform(postCommand(actor, game, "start-answering", UUID.randomUUID(), number)).andExpect(status().isOk());
    }

    private void failure(MvcResult response, String code) throws Exception {
        envelope(response);
        assertThat(data(response).isNull()).isTrue();
        assertThat(body(response).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(response.getResponse().getContentAsString()).doesNotContain("Private explanation", "Future question hidden",
                "correctOption", "questionVersionId", "fixture-hash");
        assertThat(response.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    private void revealed(MvcResult response, UUID game, boolean timed, int number, String outcome, String phase, long score) throws Exception {
        envelope(response);
        assertThat(body(response).get("error").isNull()).isTrue();
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(response.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        var value = data(response);
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("sessionId", "questionNumber", "timerEnabled",
                "selectedOption", "correctOption", "outcome", "score", "guaranteedScore", "phase", "won",
                "answerStartedAt", "expiresAt", "answeredAt", "explanation");
        assertThat(value.get("sessionId").asString()).isEqualTo(game.toString());
        assertThat(value.get("questionNumber").asInt()).isEqualTo(number);
        assertThat(value.get("timerEnabled").asBoolean()).isEqualTo(timed);
        assertThat(value.get("correctOption").asString()).isEqualTo("A");
        assertThat(value.get("explanation").asString()).isEqualTo("Private explanation " + number);
        assertThat(value.get("outcome").asString()).isEqualTo(outcome);
        assertThat(value.get("phase").asString()).isEqualTo(phase);
        assertThat(value.get("score").asLong()).isEqualTo(score);
        assertThat(value.get("answeredAt").asString()).isEqualTo(NOW.toString());
        assertThat(value.get("answerStartedAt").asString()).isEqualTo(NOW.toString());
        if (timed) assertThat(value.get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(number == 1 ? 30 : 45).toString());
        else assertThat(value.get("expiresAt").isNull()).isTrue();
        assertThat(response.getResponse().getContentAsString()).doesNotContain("Future question hidden", "questionVersionId",
                "answerId", "password", "fixture-hash", "playerId", "accountId", "authSessionId");
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void signedOwnedRunSubmitsReloadsAndReplaysThroughNextQuestionAndFinalWin(String role) throws Exception {
        var actor = actor(role); boolean timed = !role.equals("PLAYER"); UUID game = create(actor, timed);
        openAndStart(actor, game, 1);
        var active = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(active.getResponse().getContentAsString()).doesNotContain("correctOption", "explanation", "Future question hidden");
        UUID firstRequest = UUID.randomUUID();
        var first = mvc.perform(answer(actor, game, firstRequest, 1, "A")).andExpect(status().isOk()).andReturn();
        revealed(first, game, timed, 1, "CORRECT", "BETWEEN_QUESTIONS", 100);
        assertThat(data(first).get("guaranteedScore").asLong()).isEqualTo(100);
        assertThat(first.getResponse().getContentAsString()).doesNotContain("Private explanation 2");
        var before = snapshot();
        assertThat(data(mvc.perform(result(actor, game, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(first));
        var between = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(between).get("phase").asString()).isEqualTo("BETWEEN_QUESTIONS");
        assertThat(between.getResponse().getContentAsString()).doesNotContain("correctOption", "explanation", "Future question hidden");
        failure(mvc.perform(result(actor, game, 2)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
        openAndStart(actor, game, 2);
        var next = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(next).get("questionNumber").asInt()).isEqualTo(2);
        assertThat(next.getResponse().getContentAsString()).doesNotContain("correctOption", "explanation");
        var last = mvc.perform(answer(actor, game, UUID.randomUUID(), 2, "A")).andExpect(status().isOk()).andReturn();
        revealed(last, game, timed, 2, "CORRECT", "FINISHED", 200);
        assertThat(data(last).get("won").asBoolean()).isTrue();
        assertThat(data(last).get("guaranteedScore").asLong()).isEqualTo(100);
        assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("WON");
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, game)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(2);
        before = snapshot();
        var reloaded = mvc.perform(result(actor, game, 1)).andExpect(status().isOk()).andReturn();
        revealed(reloaded, game, timed, 1, "CORRECT", "BETWEEN_QUESTIONS", 100);
        assertThat(data(reloaded)).isEqualTo(data(first));
        assertThat(data(mvc.perform(answer(actor, game, firstRequest, 1, "A")).andExpect(status().isOk()).andReturn())).isEqualTo(data(first));
        assertThat(data(mvc.perform(result(actor, game, 2)).andExpect(status().isOk()).andReturn())).isEqualTo(data(last));
        assertThat(data(mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn()).get("phase").asString()).isEqualTo("FINISHED");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(create(actor, timed)).isNotEqualTo(game);
    }

    @Test void wrongAnswerRevealsOnlyPlayedQuestionAndReleasesRunWithoutWin() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game, 1);
        var response = mvc.perform(answer(actor, game, REQUEST, 1, "B")).andExpect(status().isOk()).andReturn();
        revealed(response, game, true, 1, "WRONG", "FINISHED", 0);
        assertThat(data(response).get("selectedOption").asString()).isEqualTo("B");
        assertThat(data(response).get("won").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("LOST");
        var before = snapshot();
        failure(mvc.perform(result(actor, game, 2)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
        failure(mvc.perform(postCommand(actor, game, "open-question", UUID.randomUUID(), 2))
                .andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void unplayedResultsStayHiddenAndOverdueCurrentResultCommitsOnlyItsTimeout() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        var before = snapshot();
        for (int number : new int[]{1, 2, 100}) {
            failure(mvc.perform(result(actor, game, number)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
        }
        assertThat(snapshot()).isEqualTo(before);
        // A future-result error rolls back lifecycle writes; the overdue current result can commit its TIMEOUT.
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='PRESENTING',current_question_number=1,
                    presented_at=?,presentation_expires_at=? WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(60), timestamp.minusSeconds(50), game);
        before = snapshot();
        failure(mvc.perform(result(actor, game, 2)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
        var timeout = mvc.perform(result(actor, game, 1)).andExpect(status().isOk()).andReturn();
        envelope(timeout);
        assertThat(data(timeout).get("outcome").asString()).isEqualTo("TIMEOUT");
        assertThat(data(timeout).get("selectedOption").isNull()).isTrue();
        assertThat(data(timeout).get("answeredAt").asString()).isEqualTo(NOW.minusSeconds(20).toString());
        assertThat(timeout.getResponse().getContentAsString()).doesNotContain("Future question hidden", "Private explanation 2");
        assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("FINISHED");
    }

    @Test void resultReloadUsesSavedExplanationEvenAfterCatalogVersionAndStatusChange() throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false); openAndStart(actor, game, 1);
        var original = mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().isOk()).andReturn();
        long question = questionIds.getFirst();
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                SELECT ?,question_id,2,tier,difficulty,category_id,subcategory_id,region,question_text,
                    option_a,option_b,option_c,option_d,'D','Replacement explanation',concept_key,content_hash,created_at
                FROM question_versions WHERE question_id=? AND version=1
                """, UuidCreator.getTimeOrderedEpoch(NOW), question);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED' WHERE id=?", question);
        var before = snapshot();
        var read = mvc.perform(result(actor, game, 1)).andExpect(status().isOk()).andReturn();
        revealed(read, game, false, 1, "CORRECT", "BETWEEN_QUESTIONS", 100);
        assertThat(data(read)).isEqualTo(data(original));
        assertThat(read.getResponse().getContentAsString()).doesNotContain("Replacement explanation");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void bothAnswerRoutesRequireBearerAuthentication(boolean read) throws Exception {
        String path = PATH + "/" + UUID.randomUUID() + "/answers";
        var request = read ? get(path + "/1") : post(path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":\"A\"}");
        var before = snapshot();
        failure(mvc.perform(request).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void foreignSignedPlayerCannotReadOrReplayOwnedAnswer(boolean read) throws Exception {
        var owner = actor("GUEST"); var foreign = actor("PLAYER"); UUID game = create(owner, true); openAndStart(owner, game, 1);
        mvc.perform(answer(owner, game, REQUEST, 1, "A")).andExpect(status().isOk());
        var before = snapshot();
        failure(mvc.perform(read ? result(foreign, game, 1) : answer(foreign, game, REQUEST, 1, "A"))
                .andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked-account"})
    void oldSignedBearerCannotReadOrReplayAfterPersistedEligibilityChanges(String scenario) throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false); openAndStart(actor, game, 1);
        mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().isOk());
        if (scenario.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        var before = snapshot();
        String code = scenario.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN";
        int http = scenario.equals("revoked") ? 401 : 403;
        failure(mvc.perform(result(actor, game, 1)).andExpect(status().is(http)).andReturn(), code);
        failure(mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().is(http)).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void cookieOnlyResultAndInvalidBearerAnswerDoNotAuthenticate() throws Exception {
        var before = snapshot(); UUID game = UUID.randomUUID();
        failure(mvc.perform(get(PATH + "/" + game + "/answers/1").cookie(new Cookie(cookies.refreshName(), "fixture-cookie")))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(post(PATH + "/" + game + "/answers").header(HttpHeaders.AUTHORIZATION, "Bearer invalid-fixture")
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":\"A\"}"))
                .andExpect(status().isUnauthorized()).andReturn(), "INVALID_TOKEN");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void stablePlayerCanReplayGuestRunWithCurrentAccountTokenButOldGuestTokenCannotReplay() throws Exception {
        var guest = actor("GUEST"); UUID game = create(guest, false);
        UUID open = UUID.randomUUID(); UUID start = UUID.randomUUID(); UUID answer = UUID.randomUUID();
        var opened = mvc.perform(postCommand(guest, game, "open-question", open, 1)).andExpect(status().isOk()).andReturn();
        var started = mvc.perform(postCommand(guest, game, "start-answering", start, 1)).andExpect(status().isOk()).andReturn();
        var answered = mvc.perform(answer(guest, game, answer, 1, "A")).andExpect(status().isOk()).andReturn();
        // Build only the committed identity transition; OTP/upgrade execution has separate acceptance tests.
        var linked = new TransactionTemplate(transactions).execute(tx -> {
            var player = entities.find(Player.class, guest.playerId());
            var account = new Account("replay-linked@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
            entities.persist(account); player.linkAccount(account, NOW);
            entities.find(AuthSession.class, guest.familyId()).revoke(NOW);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), account.getId(), family.getId(),
                    "Bearer " + accessTokens.issue(player, family).value());
        });
        assertThat(linked.playerId()).isEqualTo(guest.playerId());
        var before = snapshot();
        failure(mvc.perform(postCommand(guest, game, "open-question", open, 1)).andExpect(status().isForbidden()).andReturn(), "FORBIDDEN");
        failure(mvc.perform(postCommand(guest, game, "start-answering", start, 1)).andExpect(status().isForbidden()).andReturn(), "FORBIDDEN");
        failure(mvc.perform(answer(guest, game, answer, 1, "A")).andExpect(status().isForbidden()).andReturn(), "FORBIDDEN");
        assertThat(data(mvc.perform(postCommand(linked, game, "open-question", open, 1)).andExpect(status().isOk()).andReturn()))
                .isEqualTo(data(opened));
        assertThat(data(mvc.perform(postCommand(linked, game, "start-answering", start, 1)).andExpect(status().isOk()).andReturn()))
                .isEqualTo(data(started));
        var replay = mvc.perform(answer(linked, game, answer, 1, "A")).andExpect(status().isOk()).andReturn();
        revealed(replay, game, false, 1, "CORRECT", "BETWEEN_QUESTIONS", 100);
        assertThat(data(replay)).isEqualTo(data(answered));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"missing-fields", "out-of-range", "invalid-option", "string-number",
            "fractional-number", "scalar-option", "duplicate", "trailing", "malformed-id", "client-authority"})
    void strictAnswerBindingRejectsInvalidAmbiguousOrClientControlledValues(String scenario) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game, 1);
        String content = switch (scenario) {
            case "missing-fields" -> "{}";
            case "out-of-range" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":101,\"selectedOption\":\"A\"}";
            case "invalid-option" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":\"a\"}";
            case "string-number" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":\"1\",\"selectedOption\":\"A\"}";
            case "fractional-number" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1.5,\"selectedOption\":\"A\"}";
            case "scalar-option" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":true}";
            case "duplicate" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":\"A\",\"selectedOption\":\"B\"}";
            case "trailing" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":\"A\"} {}";
            case "malformed-id" -> "{\"requestId\":\"bad-id\",\"questionNumber\":1,\"selectedOption\":\"A\"}";
            case "client-authority" -> "{\"requestId\":\"" + REQUEST + "\",\"questionNumber\":1,\"selectedOption\":\"A\","
                    + "\"playerId\":\"" + actor.playerId() + "\",\"score\":999999,\"correctOption\":\"A\",\"timerEnabled\":false,\"answeredAt\":\"2099-01-01T00:00:00Z\"}";
            default -> throw new AssertionError(scenario);
        };
        var before = snapshot();
        var response = mvc.perform(answer(actor, game, REQUEST, 1, "A").content(content)).andExpect(status().isBadRequest()).andReturn();
        boolean validation = List.of("missing-fields", "out-of-range", "invalid-option").contains(scenario);
        failure(response, validation ? "VALIDATION_ERROR" : "INVALID_REQUEST");
        if (validation) {
            var fields = new ArrayList<String>();
            body(response).get("error").get("details").forEach(detail -> fields.add(detail.get("field").asString()));
            if (scenario.equals("missing-fields")) assertThat(fields).containsExactlyInAnyOrder("requestId", "questionNumber", "selectedOption");
            else assertThat(fields).containsExactly(scenario.equals("out-of-range") ? "questionNumber" : "selectedOption");
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void malformedAndBoundedResultPathsAndMissingOwnedGameHaveStableSafeErrors() throws Exception {
        var actor = actor("GUEST"); var before = snapshot(); UUID game = UUID.randomUUID();
        for (String path : List.of("not-a-uuid/answers/1", game + "/answers/not-a-number", game + "/answers/0", game + "/answers/101")) {
            failure(mvc.perform(get(PATH + "/" + path).header(HttpHeaders.AUTHORIZATION, actor.authorization()))
                    .andExpect(status().isBadRequest()).andReturn(), "INVALID_REQUEST");
        }
        failure(mvc.perform(result(actor, game, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void exactTimedExpiryReturns409WithoutAnswerResultOrPartialState() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='QUESTION_ACTIVE',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=? WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(35), timestamp.minusSeconds(25),
                timestamp.minusSeconds(30), timestamp, game);
        var before = snapshot();
        failure(mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().isConflict()).andReturn(), "GAME_ANSWER_EXPIRED");
        assertThat(snapshot()).isEqualTo(before);
        var timeout = mvc.perform(result(actor, game, 1)).andExpect(status().isOk()).andReturn();
        assertThat(data(timeout).get("outcome").asString()).isEqualTo("TIMEOUT");
        assertThat(data(timeout).get("answeredAt").asString()).isEqualTo(NOW.toString());
        assertThat(data(timeout).get("score").asLong()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game)).isZero();
    }

    @Test void foreignAndRevokedReadsCannotReconcileAnOverdueSession() throws Exception {
        var owner = actor("GUEST"); var foreign = actor("PLAYER"); UUID game = create(owner, true);
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='PRESENTING',current_question_number=1,
                    presented_at=?,presentation_expires_at=? WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(60), timestamp.minusSeconds(50), game);
        var before = snapshot();
        failure(mvc.perform(current(foreign, game)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        failure(mvc.perform(result(foreign, game, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
        jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp, owner.familyId());
        before = snapshot();
        failure(mvc.perform(current(owner, game)).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(result(owner, game, 1)).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void answerBeforeExplicitStartOrPresentationExpiryIsSafeConflict() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, false);
        mvc.perform(postCommand(actor, game, "open-question", UUID.randomUUID(), 1)).andExpect(status().isOk());
        var before = snapshot();
        failure(mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void changedOptionQuestionAndSharedActionUnderSameRequestReturn409WithoutOverwritingResult() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); UUID open = UUID.randomUUID();
        mvc.perform(postCommand(actor, game, "open-question", open, 1)).andExpect(status().isOk());
        mvc.perform(postCommand(actor, game, "start-answering", UUID.randomUUID(), 1)).andExpect(status().isOk());
        mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().isOk());
        var before = snapshot();
        failure(mvc.perform(answer(actor, game, REQUEST, 1, "B")).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(answer(actor, game, REQUEST, 2, "A")).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(answer(actor, game, open, 1, "A")).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void httpReceiptFailureRollsBackFlushedAnswerScoreAndReleaseAndReturnsSafeError() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game, 1);
        var before = snapshot();
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT test_http_answer_failure CHECK(action<>'SUBMIT_ANSWER')");
        try {
            failure(mvc.perform(answer(actor, game, REQUEST, 1, "B")).andExpect(status().isConflict()).andReturn(), "CONCURRENT_MODIFICATION");
            failure(mvc.perform(result(actor, game, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT test_http_answer_failure"); }
    }
}

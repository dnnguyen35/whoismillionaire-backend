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
import com.whoisthegambleking.backend.service.GameLifecycleBatchService;
import com.whoisthegambleking.backend.service.GameReconciliationService;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import java.time.Clock;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;

import jakarta.servlet.http.Cookie;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed-JWT HTTP contracts and confidentiality; policy/races remain service tests. */
class GameExitAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String PATH = "/api/game-sessions";
    private static final UUID REQUEST = new UUID(0, 1);
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameSessionRepository games;
    @Autowired private GameReconciliationService reconciliation;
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
                IntStream.rangeClosed(1, count).mapToObj(number -> new GameRuleRequest.Level(number == 1 ? 100L : number == 2 ? 300L : 900L, number == 1)).toList(),
                10, 86400, true, true, defaultTimer, count));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", id, timestamp);
        return id;
    }

    @BeforeEach void committedCatalogAndRule() {
        ruleId = activate(true, 3);
        jdbc.update("INSERT INTO categories(code) VALUES ('F27_6_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F27_6_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 3; number++) {
            int tier = number == 1 ? 1 : 2;
            String source = "F27_6_HTTP_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A',?,?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : number + 2, category, subcategory, tier == 1 ? "Current question" : "Future question hidden",
                    "Private explanation " + number, "exit_http_" + number, "a".repeat(64), timestamp);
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

    private MockHttpServletRequestBuilder answerResult(Actor actor, UUID game, int number) {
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

    private MockHttpServletRequestBuilder exit(Actor actor, UUID game, String action, UUID request) {
        return post(PATH + "/" + game + "/" + action).header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + request + "\"}");
    }

    private MockHttpServletRequestBuilder result(Actor actor, UUID game) {
        return get(PATH + "/" + game + "/result").header(HttpHeaders.AUTHORIZATION, actor.authorization());
    }

    private void summary(MvcResult response, UUID game, boolean timed, String outcome, boolean won, long score) throws Exception {
        envelope(response);
        assertThat(body(response).get("error").isNull()).isTrue();
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(response.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        var value = data(response);
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("sessionId", "ruleSetId", "mode", "timerEnabled",
                "result", "won", "questionNumber", "score", "guaranteedScore", "createdAt", "lastAnsweredAt", "finishedAt");
        assertThat(value.get("sessionId").asString()).isEqualTo(game.toString());
        assertThat(value.get("ruleSetId").asString()).isEqualTo(ruleId.toString());
        assertThat(value.get("mode").asString()).isEqualTo("CHALLENGE");
        assertThat(value.get("timerEnabled").asBoolean()).isEqualTo(timed);
        assertThat(value.get("result").asString()).isEqualTo(outcome);
        assertThat(value.get("won").asBoolean()).isEqualTo(won);
        assertThat(value.get("score").asLong()).isEqualTo(score);
        assertThat(value.get("finishedAt").asString()).isEqualTo(NOW.toString());
        assertThat(response.getResponse().getContentAsString()).doesNotContain("Private explanation", "Future question hidden",
                "Current question", "correctOption", "correctAnswer", "selectedOption", "questionVersionId", "fixture-hash");
    }

    private UUID reachSecondAnswer(Actor actor, UUID game) throws Exception {
        openAndStart(actor, game, 1);
        mvc.perform(answer(actor, game, UUID.randomUUID(), 1, "A")).andExpect(status().isOk());
        openAndStart(actor, game, 2); UUID request = UUID.randomUUID();
        mvc.perform(answer(actor, game, request, 2, "A")).andExpect(status().isOk());
        return request;
    }

    @Test void firstQuestionAllowsStopOnlyAfterPresentationWithNoAnswerOrPoints() throws Exception {
        var actor = actor("GUEST");
        var game = create(actor, true);
        mvc.perform(postCommand(actor, game, "open-question", UUID.randomUUID(), 1)).andExpect(status().isOk());
        failure(mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isConflict()).andReturn(),
                "GAME_SESSION_STATE_CONFLICT");
        mvc.perform(postCommand(actor, game, "start-answering", UUID.randomUUID(), 1)).andExpect(status().isOk());
        var stopped = mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isOk()).andReturn();
        summary(stopped, game, true, "STOPPED", false, 0);
        assertThat(data(stopped).get("lastAnsweredAt").isNull()).isTrue();
        assertThat(data(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn())).isEqualTo(data(stopped));
    }

    @Test void stopOnUnansweredThirdQuestionKeepsSecondPrizeAndReplaysWithoutAnAnswer() throws Exception {
        var actor = actor("PLAYER");
        var game = create(actor, false);
        reachSecondAnswer(actor, game);
        openAndStart(actor, game, 3);
        var stopped = mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isOk()).andReturn();
        summary(stopped, game, false, "STOPPED", false, 300);
        assertThat(data(stopped).get("guaranteedScore").asLong()).isEqualTo(100);
        assertThat(data(stopped).get("questionNumber").asInt()).isEqualTo(3);
        assertThat(data(mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isOk()).andReturn())).isEqualTo(data(stopped));
        assertThat(data(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn())).isEqualTo(data(stopped));
        failure(mvc.perform(answerResult(actor, game, 3)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void stopReturnsCurrentTotalAndReplaysOriginalResultAfterAnotherRunStarts(boolean timed) throws Exception {
        var actor = actor(timed ? "GUEST" : "PLAYER"); UUID game = create(actor, timed);
        reachSecondAnswer(actor, game);
        var original = mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isOk()).andReturn();
        summary(original, game, timed, "STOPPED", false, 300);
        assertThat(data(original).get("guaranteedScore").asLong()).isEqualTo(100);
        assertThat(data(original).get("questionNumber").asInt()).isEqualTo(2);
        assertThat(data(original).get("lastAnsweredAt").asString()).isEqualTo(NOW.toString());
        assertThat(create(actor, !timed)).isNotEqualTo(game);
        var before = snapshot();
        assertThat(data(mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        assertThat(data(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        failure(mvc.perform(exit(actor, game, "abandon", REQUEST)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void initialAbandonmentReloadsNullQuestionMetadataAndOldCommandRoutesRejectItsRequestSafely(boolean timed) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, timed);
        var original = mvc.perform(exit(actor, game, "abandon", REQUEST)).andExpect(status().isOk()).andReturn();
        summary(original, game, timed, "ABANDONED", false, 0);
        assertThat(data(original).get("questionNumber").isNull()).isTrue();
        assertThat(data(original).get("lastAnsweredAt").isNull()).isTrue();
        var before = snapshot();
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn(); envelope(reload);
        assertThat(data(reload).get("phase").asString()).isEqualTo("FINISHED");
        assertThat(data(reload).get("timerEnabled").asBoolean()).isEqualTo(timed);
        for (String field : List.of("questionNumber", "presentedAt", "presentationExpiresAt", "answerStartedAt", "expiresAt", "question")) {
            assertThat(data(reload).get(field).isNull()).as(field).isTrue();
        }
        assertThat(data(mvc.perform(exit(actor, game, "abandon", REQUEST)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        assertThat(data(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        for (String action : List.of("open-question", "start-answering")) {
            failure(mvc.perform(postCommand(actor, game, action, REQUEST, 1)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        }
        failure(mvc.perform(answer(actor, game, REQUEST, 1, "A")).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(answerResult(actor, game, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isZero();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void abandonmentDuringLaterPresentationPaysGuaranteeAndKeepsUnansweredKeyHidden() throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false);
        UUID priorRequest = reachSecondAnswer(actor, game);
        var prior = mvc.perform(answerResult(actor, game, 2)).andExpect(status().isOk()).andReturn();
        mvc.perform(postCommand(actor, game, "open-question", UUID.randomUUID(), 3)).andExpect(status().isOk());
        var original = mvc.perform(exit(actor, game, "abandon", REQUEST)).andExpect(status().isOk()).andReturn();
        summary(original, game, false, "ABANDONED", false, 100);
        assertThat(data(original).get("questionNumber").asInt()).isEqualTo(3);
        var before = snapshot();
        failure(mvc.perform(answerResult(actor, game, 3)).andExpect(status().isNotFound()).andReturn(), "GAME_ANSWER_NOT_FOUND");
        assertThat(data(mvc.perform(answer(actor, game, priorRequest, 2, "A")).andExpect(status().isOk()).andReturn())).isEqualTo(data(prior));
        assertThat(data(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void resultSummarizesExistingWonOrLostRunWithoutAnswerContent(boolean won) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, !won);
        for (int number = 1; number <= (won ? 3 : 1); number++) {
            openAndStart(actor, game, number);
            mvc.perform(answer(actor, game, UUID.randomUUID(), number, won ? "A" : "B")).andExpect(status().isOk());
        }
        var before = snapshot();
        summary(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn(), game, !won, won ? "WON" : "LOST", won, won ? 900 : 0);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void unfinishedWrongPhaseMissingAndMalformedSessionErrorsAreStableAndDoNotWrite() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); var before = snapshot();
        failure(mvc.perform(result(actor, game)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        failure(mvc.perform(exit(actor, game, "stop", REQUEST)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        failure(mvc.perform(result(actor, UUID.randomUUID())).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        failure(mvc.perform(get(PATH + "/not-a-uuid/result").header(HttpHeaders.AUTHORIZATION, actor.authorization()))
                .andExpect(status().isBadRequest()).andReturn(), "INVALID_REQUEST");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"stop", "abandon", "result"})
    void everyNewRouteRequiresBearerAuthentication(String action) throws Exception {
        String path = PATH + "/" + UUID.randomUUID() + "/" + action;
        var request = action.equals("result") ? get(path) : post(path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"requestId\":\"" + REQUEST + "\"}");
        var before = snapshot();
        failure(mvc.perform(request).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void cookieOnlyExitAndInvalidBearerResultCannotAuthenticate() throws Exception {
        var before = snapshot(); String path = PATH + "/" + UUID.randomUUID();
        failure(mvc.perform(post(path + "/abandon").cookie(new Cookie(cookies.refreshName(), "fixture-cookie"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + REQUEST + "\"}"))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(get(path + "/result").header(HttpHeaders.AUTHORIZATION, "Bearer invalid-fixture"))
                .andExpect(status().isUnauthorized()).andReturn(), "INVALID_TOKEN");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void foreignSignedPlayerCannotReadOrReplayExitThroughAnyNewRoute() throws Exception {
        var owner = actor("GUEST"); var foreign = actor("PLAYER"); UUID game = create(owner, true);
        mvc.perform(exit(owner, game, "abandon", REQUEST)).andExpect(status().isOk());
        var before = snapshot();
        for (String action : List.of("stop", "abandon")) {
            failure(mvc.perform(exit(foreign, game, action, REQUEST)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        }
        failure(mvc.perform(result(foreign, game)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked"})
    void persistedEligibilityChangesBlockExitReplayAndResultBeforeReceiptAccess(String state) throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false);
        mvc.perform(exit(actor, game, "abandon", REQUEST)).andExpect(status().isOk());
        if (state.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        var before = snapshot(); int http = state.equals("revoked") ? 401 : 403;
        String code = state.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN";
        for (String action : List.of("stop", "abandon")) {
            failure(mvc.perform(exit(actor, game, action, REQUEST)).andExpect(status().is(http)).andReturn(), code);
        }
        failure(mvc.perform(result(actor, game)).andExpect(status().is(http)).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @CsvSource({"stop,missing", "abandon,null", "stop,malformed", "abandon,scalar",
            "stop,duplicate", "abandon,trailing", "abandon,authority"})
    void strictExitBindingRejectsMissingAmbiguousOrClientControlledValues(String action, String input) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        String valid = "{\"requestId\":\"" + REQUEST + "\"}";
        String content = switch (input) {
            case "missing" -> "{}";
            case "null" -> "{\"requestId\":null}";
            case "malformed" -> "{\"requestId\":\"bad-id\"}";
            case "scalar" -> "{\"requestId\":true}";
            case "duplicate" -> "{\"requestId\":\"" + REQUEST + "\",\"requestId\":\"" + UUID.randomUUID() + "\"}";
            case "trailing" -> valid + " {}";
            case "authority" -> valid.substring(0, valid.length() - 1) + ",\"playerId\":\"" + actor.playerId()
                    + "\",\"score\":999,\"timerEnabled\":false,\"result\":\"WON\",\"finishedAt\":\"2099-01-01T00:00:00Z\"}";
            default -> throw new AssertionError(input);
        };
        var before = snapshot();
        var response = mvc.perform(exit(actor, game, action, REQUEST).content(content)).andExpect(status().isBadRequest()).andReturn();
        boolean validation = input.equals("missing") || input.equals("null");
        failure(response, validation ? "VALIDATION_ERROR" : "INVALID_REQUEST");
        if (validation) assertThat(body(response).get("error").get("details").get(0).get("field").asString()).isEqualTo("requestId");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void dueTimeoutRejectsAbandonmentWithRollbackAndResultCommitsSafeLostSummary() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='QUESTION_ACTIVE',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=? WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(35), timestamp.minusSeconds(25),
                timestamp.minusSeconds(30), timestamp, game);
        var before = snapshot();
        failure(mvc.perform(exit(actor, game, "abandon", REQUEST)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
        summary(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn(), game, true, "LOST", false, 0);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game)).isZero();
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void receiptFailureRollsBackHttpExitThenSameIdRetryReleasesRunAndLaterBatchLeavesItAlone(boolean stop) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, stop);
        reachSecondAnswer(actor, game);
        String action = stop ? "stop" : "abandon";
        var before = snapshot();
        // Parent fixture guards this context's disposable H2 URL; restore the test-only CHECK in finally.
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT test_f27_exit_failure CHECK (action NOT IN ('STOP','ABANDON'))");
        try {
            failure(mvc.perform(exit(actor, game, action, REQUEST)).andExpect(status().isConflict()).andReturn(), "CONCURRENT_MODIFICATION");
            assertThat(snapshot()).isEqualTo(before);
            failure(mvc.perform(result(actor, game)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT test_f27_exit_failure"); }
        var original = mvc.perform(exit(actor, game, action, REQUEST)).andExpect(status().isOk()).andReturn();
        summary(original, game, stop, stop ? "STOPPED" : "ABANDONED", false, stop ? 300 : 100);
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, game)).isNull();
        var terminal = snapshot();
        // No ambient TX: only discovery's cutoff advances; processing would still use the proxied reconciler.
        var later = new GameLifecycleBatchService(games, reconciliation, Clock.fixed(NOW.plusSeconds(90000), ZoneOffset.UTC), 100);
        assertThat(later.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
        assertThat(data(mvc.perform(exit(actor, game, action, REQUEST)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        assertThat(data(mvc.perform(result(actor, game)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        assertThat(snapshot()).isEqualTo(terminal);
    }

}

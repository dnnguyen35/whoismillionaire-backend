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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed-JWT Controller -> service -> H2 history contract; query/service branches remain F37.1/F37.2. */
class GameHistoryAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String ROOT = "/api/game-sessions";
    private static final String HISTORY = ROOT + "/history";
    @Autowired private GameRuleVersionService versions;
    private final List<UUID> players = new ArrayList<>();
    private long category;
    private long subcategory;
    private long question;
    private UUID rule;
    private final OffsetDateTime timestamp = NOW.atOffset(ZoneOffset.UTC);

    private record Actor(UUID playerId, UUID accountId, UUID familyId, String authorization) {}

    private Actor actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            boolean guest = role.equals("GUEST");
            var player = new Player("History " + role, AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (!guest) {
                account = new Account(role.toLowerCase(java.util.Locale.ROOT) + "-history@example.test", "fixture-hash", AccountRole.valueOf(role), NOW);
                entities.persist(account); player.linkAccount(account, NOW);
            }
            entities.persist(player); players.add(player.getId());
            var family = new AuthSession(player, guest ? PrincipalType.GUEST : PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), guest ? null : account.getId(), family.getId(), "Bearer " + accessTokens.issue(player, family).value());
        });
    }

    @BeforeEach void catalogAndRules() {
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, true));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", rule, timestamp);
        jdbc.update("INSERT INTO categories(code) VALUES ('F37_3_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F37_3_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F37_3_HTTP_1','ACTIVE',1,?,?)", timestamp, timestamp);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F37_3_HTTP_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private history question','A','B','C','D','A','Private explanation','history_http',?,?)
                """, UuidCreator.getTimeOrderedEpoch(NOW), question, category, subcategory, "a".repeat(64), timestamp);
    }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (UUID player : players) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE player_id=?
                    """, player);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_sessions WHERE player_id=?", player);
        }
        if (question != 0) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private MockHttpServletRequestBuilder history(Actor actor) { return get(HISTORY).header(HttpHeaders.AUTHORIZATION, actor.authorization()); }
    private String requestId() { return "{\"requestId\":\"" + UUID.randomUUID() + "\"}"; }
    private MockHttpServletRequestBuilder command(Actor actor, UUID game, String action, String body) {
        return post(ROOT + "/" + game + "/" + action).header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private UUID create(Actor actor, boolean timed) throws Exception {
        var created = mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, actor.authorization()).contentType(MediaType.APPLICATION_JSON)
                .content(requestId().replace("}", ",\"timerEnabled\":" + timed + "}"))).andExpect(status().isCreated()).andReturn();
        return UUID.fromString(data(created).get("sessionId").asString());
    }

    private UUID finished(Actor actor, boolean timed, boolean won) throws Exception {
        UUID game = create(actor, timed);
        if (!won) mvc.perform(command(actor, game, "abandon", requestId())).andExpect(status().isOk());
        else {
            mvc.perform(command(actor, game, "open-question", requestId().replace("}", ",\"questionNumber\":1}"))).andExpect(status().isOk());
            mvc.perform(command(actor, game, "start-answering", requestId().replace("}", ",\"questionNumber\":1}"))).andExpect(status().isOk());
            mvc.perform(command(actor, game, "answers", requestId().replace("}", ",\"questionNumber\":1,\"selectedOption\":\"A\"}")))
                    .andExpect(status().isOk());
        }
        return game;
    }

    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID")).isNotBlank();
        assertThat(result.getResponse().getCookies()).isEmpty(); assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(body(result).toString()).doesNotContain("Private history question", "Private explanation", "correctAnswer",
                "correctOption", "selectedOption", "password", "credential", "authSessionId", "audioUrl", "fixture-hash");
    }

    private void success(MvcResult result, int page, int size, long total) {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        var value = data(result);
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        assertThat(value.get("page").asInt()).isEqualTo(page); assertThat(value.get("size").asInt()).isEqualTo(size);
        assertThat(value.get("totalElements").asLong()).isEqualTo(total);
        assertThat(value.get("totalPages").asInt()).isEqualTo((int) ((total + size - 1) / size));
    }

    private void failure(MvcResult result, String code) {
        envelope(result); assertThat(data(result).isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void eachCurrentOwnerReadsOnlyTheirSafeFinalHistoryAndExistingResultContract(String role) throws Exception {
        var actor = actor(role); var outsider = actor("GUEST");
        UUID abandoned = finished(actor, true, false); UUID won = finished(actor, false, true);
        UUID foreign = finished(outsider, true, true); create(actor, true);
        var expected = jdbc.queryForList("SELECT id FROM game_sessions WHERE player_id=? AND phase='FINISHED' ORDER BY finished_at DESC,id DESC", UUID.class, actor.playerId());
        var before = snapshot();
        var response = mvc.perform(history(actor)).andExpect(status().isOk()).andReturn(); success(response, 0, 20, 2);
        var rows = data(response).get("content"); assertThat(rows.size()).isEqualTo(2);
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index); String id = row.get("sessionId").asString();
            assertThat(id).isEqualTo(expected.get(index).toString()).isNotEqualTo(foreign.toString());
            assertThat(row.propertyNames()).containsExactlyInAnyOrder("sessionId", "ruleSetId", "mode", "timerEnabled", "result",
                    "won", "questionNumber", "score", "guaranteedScore", "createdAt", "lastAnsweredAt", "finishedAt");
            assertThat(row.get("ruleSetId").asString()).isEqualTo(rule.toString()); assertThat(row.get("mode").asString()).isEqualTo("CHALLENGE");
            var detail = mvc.perform(get(ROOT + "/" + id + "/result").header(HttpHeaders.AUTHORIZATION, actor.authorization()))
                    .andExpect(status().isOk()).andReturn(); envelope(detail);
            assertThat(row).isEqualTo(data(detail));
            boolean winner = id.equals(won.toString());
            assertThat(row.get("won").asBoolean()).isEqualTo(winner);
            assertThat(row.get("score").asLong()).isEqualTo(winner ? 100 : 0);
            assertThat(row.get("timerEnabled").asBoolean()).isEqualTo(!winner);
            if (!winner) assertThat(id).isEqualTo(abandoned.toString());
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void queryFiltersPagesAndEmptyTailUseTheSameBoundedMetadataContract() throws Exception {
        var actor = actor("GUEST"); finished(actor, true, false); UUID untimed = finished(actor, false, true); finished(actor, true, true);
        var expected = jdbc.queryForList("SELECT id FROM game_sessions WHERE player_id=? ORDER BY finished_at DESC,id DESC", UUID.class, actor.playerId());
        var before = snapshot(); var collected = new ArrayList<UUID>();
        for (int page = 0; page < 3; page++) {
            var response = mvc.perform(history(actor).queryParam("page", Integer.toString(page)).queryParam("size", "1"))
                    .andExpect(status().isOk()).andReturn(); success(response, page, 1, 3);
            collected.add(UUID.fromString(data(response).get("content").get(0).get("sessionId").asString()));
        }
        assertThat(collected).containsExactlyElementsOf(expected).doesNotHaveDuplicates();
        var filtered = mvc.perform(history(actor).queryParam("timerEnabled", "false").queryParam("result", "WON"))
                .andExpect(status().isOk()).andReturn(); success(filtered, 0, 20, 1);
        assertThat(data(filtered).get("content").get(0).get("sessionId").asString()).isEqualTo(untimed.toString());
        var empty = mvc.perform(history(actor).queryParam("timerEnabled", "false").queryParam("result", "ABANDONED"))
                .andExpect(status().isOk()).andReturn(); success(empty, 0, 20, 0);
        assertThat(data(empty).get("content").isEmpty()).isTrue();
        var tail = mvc.perform(history(actor).queryParam("page", "10000").queryParam("size", "100"))
                .andExpect(status().isOk()).andReturn(); success(tail, 10000, 100, 3);
        assertThat(data(tail).get("content").isEmpty()).isTrue(); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anOwnerWithNoCompletedRunsCannotReadAnotherPlayersHistoryOrResult() throws Exception {
        var owner = actor("PLAYER"); var other = actor("GUEST"); UUID foreign = finished(owner, true, true);
        var before = snapshot();
        var empty = mvc.perform(history(other)).andExpect(status().isOk()).andReturn(); success(empty, 0, 20, 0);
        assertThat(data(empty).get("content").isEmpty()).isTrue();
        failure(mvc.perform(get(ROOT + "/" + foreign + "/result").header(HttpHeaders.AUTHORIZATION, other.authorization()))
                .andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        failure(mvc.perform(history(other).queryParam("playerId", owner.playerId().toString()))
                .andExpect(status().isBadRequest()).andReturn(), "INVALID_FILTER");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked"})
    void persistedFamilyRevocationOrAccountLockDeniesAnOtherwiseValidSignedToken(String state) throws Exception {
        var actor = actor(state.equals("revoked") ? "GUEST" : "PLAYER"); finished(actor, true, false);
        if (state.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        var before = snapshot();
        failure(mvc.perform(history(actor)).andExpect(status().is(state.equals("revoked") ? 401 : 403)).andReturn(),
                state.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anonymousOrCookieOnlyRequestsCannotReadHistory() throws Exception {
        var before = snapshot();
        failure(mvc.perform(get(HISTORY)).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(get(HISTORY).cookie(new Cookie("access_token", "fixture")))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "duplicate", "blank", "oversized", "booleanAlias", "badBoolean",
            "badEnum", "badNumber", "pageBound", "sizeBound", "padded"})
    void malformedOrUnsupportedQueryNeverReturnsHistory(String invalid) throws Exception {
        var actor = actor("GUEST"); finished(actor, true, false); var before = snapshot();
        var request = history(actor); String code = "INVALID_FILTER";
        switch (invalid) {
            case "unknown" -> request.queryParam("sort", "score");
            case "duplicate" -> request.queryParam("page", "0", "1");
            case "blank" -> request.queryParam("result", "");
            case "oversized" -> request.queryParam("page", "0000000000000000");
            case "booleanAlias" -> request.queryParam("timerEnabled", "yes");
            case "badBoolean" -> { request.queryParam("timerEnabled", "perhaps"); code = "INVALID_REQUEST"; }
            case "badEnum" -> { request.queryParam("result", "WINNER"); code = "INVALID_REQUEST"; }
            case "badNumber" -> { request.queryParam("page", "NaN"); code = "INVALID_REQUEST"; }
            case "pageBound" -> request.queryParam("page", "10001");
            case "sizeBound" -> request.queryParam("size", "0");
            default -> request.queryParam("result", " WON ");
        }
        failure(mvc.perform(request).andExpect(status().isBadRequest()).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }
}

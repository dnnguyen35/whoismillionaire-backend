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
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed-JWT summary HTTP contract; aggregate/Clock/lock branches remain in F37.4 tests. */
class PlayerAchievementAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String ROOT = "/api/game-sessions";
    private static final String SUMMARY = "/api/players/me/achievements";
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
            var player = new Player("Summary " + role, AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (!guest) {
                account = new Account(role.toLowerCase(java.util.Locale.ROOT) + "-summary@example.test", "fixture-hash", AccountRole.valueOf(role), NOW);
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F37_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F37_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F37_5_HTTP_1','ACTIVE',1,?,?)", timestamp, timestamp);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F37_5_HTTP_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private summary question','A','B','C','D','A','Private explanation','achievement_http',?,?)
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

    private MockHttpServletRequestBuilder summary(Actor actor) { return get(SUMMARY).header(HttpHeaders.AUTHORIZATION, actor.authorization()); }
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
        assertThat(body(result).toString()).doesNotContain("Private summary question", "Private explanation", "correctAnswer",
                "correctOption", "selectedOption", "password", "credential", "authSessionId", "audioUrl", "fixture-hash");
    }

    private JsonNode success(MvcResult result) {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        var groups = data(result); assertThat(groups.isArray()).isTrue(); assertThat(groups.size()).isEqualTo(2);
        assertThat(groups.get(0).get("timerEnabled").asBoolean()).isTrue();
        assertThat(groups.get(1).get("timerEnabled").asBoolean()).isFalse();
        for (var group : groups) {
            assertThat(group.propertyNames()).containsExactlyInAnyOrder("timerEnabled", "completedCount", "winCount", "rules");
            assertThat(group.get("rules").isArray()).isTrue();
            for (var entry : group.get("rules")) {
                assertThat(entry.propertyNames()).containsExactlyInAnyOrder("ruleSetId", "questionCount", "completedCount", "winCount", "bestScore");
            }
        }
        return groups;
    }

    private void counts(JsonNode group, long completed, long wins, int ruleCount) {
        assertThat(group.get("completedCount").asLong()).isEqualTo(completed);
        assertThat(group.get("winCount").asLong()).isEqualTo(wins);
        assertThat(group.get("rules").size()).isEqualTo(ruleCount);
    }

    private void rule(JsonNode group, UUID id, long completed, long wins, long best) {
        JsonNode found = null;
        for (var entry : group.get("rules")) if (entry.get("ruleSetId").asString().equals(id.toString())) found = entry;
        assertThat(found).isNotNull();
        assertThat(found.get("questionCount").asInt()).isEqualTo(1);
        assertThat(found.get("completedCount").asLong()).isEqualTo(completed);
        assertThat(found.get("winCount").asLong()).isEqualTo(wins);
        assertThat(found.get("bestScore").asLong()).isEqualTo(best);
    }

    private void failure(MvcResult result, String code) {
        envelope(result); assertThat(data(result).isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void eachOwnerReadsTheirExactSummaryAcrossRuleVersionsAndTimingWithoutWrites(String role) throws Exception {
        var owner = actor(role); var outsider = actor("GUEST");
        finished(owner, true, true); finished(owner, true, false); finished(owner, false, true);
        UUID alternate = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(900L, true)), 10, 120, true, true, true));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", alternate, timestamp);
        finished(owner, true, true); finished(outsider, false, true); create(owner, true);
        var before = snapshot();
        var groups = success(mvc.perform(summary(owner)).andExpect(status().isOk()).andReturn());
        counts(groups.get(0), 3, 2, 2); counts(groups.get(1), 1, 1, 1);
        rule(groups.get(0), rule, 2, 1, 100); rule(groups.get(0), alternate, 1, 1, 900);
        rule(groups.get(1), rule, 1, 1, 100);
        var ordered = new ArrayList<String>();
        for (var entry : groups.get(0).get("rules")) ordered.add(entry.get("ruleSetId").asString());
        assertThat(ordered).isSorted();
        var foreign = success(mvc.perform(summary(outsider)).andExpect(status().isOk()).andReturn());
        counts(foreign.get(0), 0, 0, 0); counts(foreign.get(1), 1, 1, 1);
        rule(foreign.get(1), alternate, 1, 1, 900);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void emptyOwnerGetsZeroGroupsEvenWhenAnotherPlayerHasFinishedRuns() throws Exception {
        var empty = actor("GUEST"); var other = actor("PLAYER"); finished(other, true, true);
        var before = snapshot();
        var groups = success(mvc.perform(summary(empty)).andExpect(status().isOk()).andReturn());
        counts(groups.get(0), 0, 0, 0); counts(groups.get(1), 0, 0, 0);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked"})
    void persistedRevocationOrAccountLockDeniesAnOtherwiseValidSignedToken(String state) throws Exception {
        var owner = actor(state.equals("revoked") ? "GUEST" : "PLAYER"); finished(owner, true, false);
        if (state.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", owner.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", owner.accountId());
        var before = snapshot();
        failure(mvc.perform(summary(owner)).andExpect(status().is(state.equals("revoked") ? 401 : 403)).andReturn(),
                state.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anonymousAndCookieOnlyRequestsCannotReadSummary() throws Exception {
        var before = snapshot();
        failure(mvc.perform(get(SUMMARY)).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(get(SUMMARY).cookie(new Cookie("access_token", "fixture")))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void unsupportedOwnerAndTimingQueryParametersCannotChangeTheSummaryScope() throws Exception {
        var owner = actor("GUEST"); var other = actor("PLAYER"); finished(other, true, true);
        var before = snapshot();
        failure(mvc.perform(summary(owner).queryParam("playerId", other.playerId().toString()))
                .andExpect(status().isBadRequest()).andReturn(), "INVALID_FILTER");
        failure(mvc.perform(summary(owner).queryParam("timerEnabled", "true"))
                .andExpect(status().isBadRequest()).andReturn(), "INVALID_FILTER");
        assertThat(snapshot()).isEqualTo(before);
    }
}

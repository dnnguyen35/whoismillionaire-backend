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
import java.util.Locale;
import java.time.Instant;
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

/** Signed-JWT leaderboard HTTP boundary; SQL/calendar/auth wait matrices remain F38.2–F38.4. */
class LeaderboardAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String ROOT = "/api/game-sessions";
    private static final String LEADERBOARD = "/api/leaderboard";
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
            var player = new Player("Leaderboard " + role, AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (!guest) {
                account = new Account(role.toLowerCase(Locale.ROOT) + "-" + player.getId() + "@leaderboard.test", "fixture-hash", AccountRole.valueOf(role), NOW);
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
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, false));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", rule, timestamp);
        jdbc.update("INSERT INTO categories(code) VALUES ('F38_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F38_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F38_5_HTTP_1','ACTIVE',1,?,?)", timestamp, timestamp);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F38_5_HTTP_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private leaderboard question','A','B','C','D','A','Private explanation','leaderboard_http',?,?)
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

    private MockHttpServletRequestBuilder board(Actor actor) { return get(LEADERBOARD).header(HttpHeaders.AUTHORIZATION, actor.authorization()); }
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
        assertThat(body(result).toString()).doesNotContain("Private leaderboard question", "Private explanation", "correctAnswer",
                "correctOption", "selectedOption", "sessionId", "accountId", "email", "password", "credential", "authSessionId", "audioUrl", "fixture-hash");
    }

    private JsonNode success(MvcResult result, UUID version, boolean timed, String period, int page, int size, long total) {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        var value = data(result);
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("mode", "ruleSetId", "questionCount", "timerEnabled",
                "period", "timeZone", "periodStart", "periodEnd", "entries");
        assertThat(value.get("mode").asString()).isEqualTo("CHALLENGE");
        assertThat(value.get("ruleSetId").asString()).isEqualTo(version.toString());
        assertThat(value.get("questionCount").asInt()).isEqualTo(1);
        assertThat(value.get("timerEnabled").asBoolean()).isEqualTo(timed);
        assertThat(value.get("period").asString()).isEqualTo(period);
        assertThat(value.get("timeZone").asString()).isEqualTo("Asia/Ho_Chi_Minh");
        if (period.equals("ALL_TIME")) {
            assertThat(value.get("periodStart").isNull()).isTrue(); assertThat(value.get("periodEnd").isNull()).isTrue();
        }
        var entries = value.get("entries");
        assertThat(entries.propertyNames()).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        assertThat(entries.get("page").asInt()).isEqualTo(page); assertThat(entries.get("size").asInt()).isEqualTo(size);
        assertThat(entries.get("totalElements").asLong()).isEqualTo(total);
        assertThat(entries.get("totalPages").asInt()).isEqualTo((int) ((total + size - 1) / size));
        var rows = entries.get("content");
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            assertThat(row.propertyNames()).containsExactlyInAnyOrder("rank", "playerId", "nickname", "avatarCode", "score", "finishedAt");
            assertThat(row.get("rank").asLong()).isEqualTo((long) page * size + index + 1);
        }
        return value;
    }

    private void failure(MvcResult result, String code) {
        envelope(result); assertThat(data(result).isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void everyCurrentViewerRoleReadsOnlyEligibleSafePlayerRowsWithDefaultsAndNoWrites(String role) throws Exception {
        var viewer = actor(role); var ranked = actor("PLAYER");
        var guest = role.equals("GUEST") ? viewer : actor("GUEST");
        var admin = role.equals("ADMIN") ? viewer : actor("ADMIN");
        finished(ranked, true, true); finished(ranked, false, true);
        finished(guest, true, true); finished(admin, true, true); create(viewer, true);
        var before = snapshot();
        var result = mvc.perform(board(viewer)).andExpect(status().isOk()).andReturn();
        var value = success(result, rule, true, "ALL_TIME", 0, 20, 1);
        var rows = value.get("entries").get("content"); assertThat(rows.size()).isEqualTo(1);
        assertThat(rows.get(0).get("playerId").asString()).isEqualTo(ranked.playerId().toString());
        assertThat(rows.get(0).get("nickname").asString()).isEqualTo("Leaderboard PLAYER");
        assertThat(rows.get(0).get("avatarCode").asString()).isEqualTo("AVATAR_01");
        assertThat(rows.get(0).get("score").asLong()).isEqualTo(100);
        assertThat(Instant.parse(rows.get(0).get("finishedAt").asString())).isEqualTo(NOW);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void explicitUppercaseHistoricalRuleAndUntimedWeekDoNotMixWithTheNewActiveLadder() throws Exception {
        var viewer = actor("GUEST"); var ranked = actor("PLAYER");
        finished(ranked, true, true); finished(ranked, false, true);
        UUID alternate = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(900L, true)), 10, 120, true, true, true));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", alternate, timestamp);
        finished(ranked, true, true);
        var before = snapshot();
        var active = success(mvc.perform(board(viewer)).andExpect(status().isOk()).andReturn(), alternate, true, "ALL_TIME", 0, 20, 1);
        assertThat(active.get("entries").get("content").get(0).get("score").asLong()).isEqualTo(900);
        var old = success(mvc.perform(board(viewer).queryParam("ruleSetId", rule.toString().toUpperCase(Locale.ROOT))
                .queryParam("timerEnabled", "false").queryParam("period", "WEEK").queryParam("page", "0").queryParam("size", "1"))
                .andExpect(status().isOk()).andReturn(), rule, false, "WEEK", 0, 1, 1);
        assertThat(old.get("entries").get("content").get(0).get("score").asLong()).isEqualTo(100);
        assertThat(old.get("periodStart").asString()).isEqualTo("2026-12-06T17:00:00Z");
        assertThat(old.get("periodEnd").asString()).isEqualTo("2026-12-13T17:00:00Z");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void explicitPeriodQueryEnumsReturnTheServerVietnamWindowMetadata() throws Exception {
        var viewer = actor("GUEST"); finished(actor("PLAYER"), true, true); var before = snapshot();
        for (String period : List.of("DAY", "WEEK", "ALL_TIME")) {
            var value = success(mvc.perform(board(viewer).queryParam("period", period)).andExpect(status().isOk()).andReturn(),
                    rule, true, period, 0, 20, 1);
            if (!period.equals("ALL_TIME")) {
                assertThat(value.get("periodStart").asString()).isEqualTo("2026-12-06T17:00:00Z");
                assertThat(value.get("periodEnd").asString()).isEqualTo(period.equals("DAY") ? "2026-12-07T17:00:00Z" : "2026-12-13T17:00:00Z");
            }
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void pageBindingRetainsGlobalRanksAndTotalsOnPartialAndEmptyTailIncludingMaximumOffset() throws Exception {
        var viewer = actor("GUEST");
        for (int number = 0; number < 3; number++) finished(actor("PLAYER"), true, true);
        var expected = jdbc.queryForList("SELECT player_id FROM game_sessions WHERE rule_set_id=? AND phase='FINISHED' AND timer_enabled=TRUE ORDER BY score DESC,finished_at,id", UUID.class, rule);
        var before = snapshot(); var collected = new ArrayList<UUID>();
        for (int page = 0; page < 2; page++) {
            var value = success(mvc.perform(board(viewer).queryParam("page", Integer.toString(page)).queryParam("size", "2"))
                    .andExpect(status().isOk()).andReturn(), rule, true, "ALL_TIME", page, 2, 3);
            for (var row : value.get("entries").get("content")) collected.add(UUID.fromString(row.get("playerId").asString()));
        }
        assertThat(collected).containsExactlyElementsOf(expected).doesNotHaveDuplicates();
        var tail = success(mvc.perform(board(viewer).queryParam("page", "2").queryParam("size", "2"))
                .andExpect(status().isOk()).andReturn(), rule, true, "ALL_TIME", 2, 2, 3);
        assertThat(tail.get("entries").get("content").isEmpty()).isTrue();
        var maximum = success(mvc.perform(board(viewer).queryParam("page", "10000").queryParam("size", "100"))
                .andExpect(status().isOk()).andReturn(), rule, true, "ALL_TIME", 10000, 100, 3);
        assertThat(maximum.get("entries").get("content").isEmpty()).isTrue(); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void unavailableDefaultAndUnknownExplicitRuleHaveStableStatusesWhileSupportedEmptyHistoryRemainsReadable() throws Exception {
        var viewer = actor("GUEST"); finished(viewer, true, true);
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=NULL,activated_at=NULL,revision=0 WHERE mode='CHALLENGE'");
        var before = snapshot();
        failure(mvc.perform(board(viewer)).andExpect(status().isServiceUnavailable()).andReturn(), "GAME_RULE_UNAVAILABLE");
        failure(mvc.perform(board(viewer).queryParam("ruleSetId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound()).andReturn(), "GAME_RULE_NOT_FOUND");
        var empty = success(mvc.perform(board(viewer).queryParam("ruleSetId", rule.toString()))
                .andExpect(status().isOk()).andReturn(), rule, true, "ALL_TIME", 0, 20, 0);
        assertThat(empty.get("entries").get("content").isEmpty()).isTrue(); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void omittedTimingDoesNotSilentlyFallBackToAnUntimedOnlyRulesCreationDefault() throws Exception {
        var viewer = actor("GUEST");
        UUID untimedOnly = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, false, true, false));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", untimedOnly, timestamp);
        var before = snapshot();
        failure(mvc.perform(board(viewer)).andExpect(status().isBadRequest()).andReturn(), "GAME_TIMER_NOT_SUPPORTED");
        success(mvc.perform(board(viewer).queryParam("timerEnabled", "false"))
                .andExpect(status().isOk()).andReturn(), untimedOnly, false, "ALL_TIME", 0, 20, 0);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked"})
    void persistedRevocationOrAccountLockDeniesAnOtherwiseValidSignedViewerToken(String state) throws Exception {
        var viewer = actor(state.equals("revoked") ? "GUEST" : "PLAYER");
        if (state.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", viewer.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", viewer.accountId());
        var before = snapshot();
        failure(mvc.perform(board(viewer)).andExpect(status().is(state.equals("revoked") ? 401 : 403)).andReturn(),
                state.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anonymousAndCookieOnlyRequestsCannotReadLeaderboards() throws Exception {
        var before = snapshot();
        failure(mvc.perform(get(LEADERBOARD)).andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(get(LEADERBOARD).cookie(new Cookie("access_token", "fixture")))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"owner", "duplicate", "blank", "padded", "oversized", "booleanAlias", "shortUuid",
            "badUuid", "badPeriod", "badBoolean", "badNumber", "pageRange", "sizeRange"})
    void unsupportedRawOrMalformedTypedCriteriaReturnStableErrorsWithoutDataOrWrites(String invalid) throws Exception {
        var viewer = actor("GUEST"); var before = snapshot(); var request = board(viewer); String code = "INVALID_FILTER";
        switch (invalid) {
            case "owner" -> request.queryParam("playerId", viewer.playerId().toString());
            case "duplicate" -> request.queryParam("page", "0", "1");
            case "blank" -> request.queryParam("ruleSetId", "");
            case "padded" -> request.queryParam("page", " 0 ");
            case "oversized" -> request.queryParam("page", "0000000000001");
            case "booleanAlias" -> request.queryParam("timerEnabled", "yes");
            case "shortUuid" -> request.queryParam("ruleSetId", "1-1-1-1-1");
            case "badUuid" -> { request.queryParam("ruleSetId", "not-a-uuid"); code = "INVALID_REQUEST"; }
            case "badPeriod" -> { request.queryParam("period", "MONTH"); code = "INVALID_REQUEST"; }
            case "badBoolean" -> { request.queryParam("timerEnabled", "perhaps"); code = "INVALID_REQUEST"; }
            case "badNumber" -> { request.queryParam("page", "NaN"); code = "INVALID_REQUEST"; }
            case "pageRange" -> request.queryParam("page", "10001");
            default -> request.queryParam("size", "0");
        }
        failure(mvc.perform(request).andExpect(status().isBadRequest()).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }
}

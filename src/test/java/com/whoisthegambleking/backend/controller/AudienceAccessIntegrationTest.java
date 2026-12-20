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
import org.junit.jupiter.params.provider.CsvSource;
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

/** Real signed-JWT command/current contracts; synchronized contention remains F33.6. */
class AudienceAccessIntegrationTest extends AuthenticationHttpSupport {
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F33_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F33_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F33_5_HTTP_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A','Private explanation',?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : 4, category, subcategory, tier == 1 ? "Current question" : "Future question hidden",
                    "audience_http_" + tier, "a".repeat(64), timestamp);
        }
    }

    @AfterEach void removeOnlyOwnedGameAndCatalogFixtures() {
        for (UUID player : playerIds) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_audience_uses WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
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

    private static final UUID START = new UUID(0, 2);
    private static final UUID HELP = new UUID(0, 3);

    private MockHttpServletRequestBuilder help(Actor actor, UUID game, UUID request, int number) {
        return postCommand(actor, game, "lifelines/ask-audience", request, number);
    }

    private MvcResult[] openAndStart(Actor actor, UUID game) throws Exception {
        return new MvcResult[]{mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isOk()).andReturn(),
                mvc.perform(postCommand(actor, game, "start-answering", START, 1)).andExpect(status().isOk()).andReturn()};
    }

    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID")).isNotBlank();
        assertThat(result.getResponse().getCookies()).isEmpty();
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(body(result).toString()).doesNotContain("correctOption", "correctAnswer", "explanation", "Private explanation",
                "password", "credential", "audienceId", "fiftyFiftyId", "Future question hidden");
    }

    private void failure(MvcResult result, String code) {
        envelope(result);
        assertThat(body(result).get("data").isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    private void success(MvcResult result) {
        envelope(result);
        assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
    }

    private MockHttpServletRequestBuilder answer(Actor actor, UUID game, UUID request, int number, String option) {
        return post(PATH + "/" + game + "/answers").header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + request + "\",\"questionNumber\":"
                        + number + ",\"selectedOption\":\"" + option + "\"}");
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER"})
    void signedOwnerUsesReplaysAndReloadsOriginalPollWithScopedMetadata(String role) throws Exception {
        var actor = actor(role); boolean timed = role.equals("GUEST"); UUID game = create(actor, timed);
        var initial = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(initial).get("audience").get("used").asBoolean()).isFalse();
        assertThat(data(initial).get("audience").get("percentages").isEmpty()).isTrue();
        var receipts = openAndStart(actor, game);
        var before = snapshot();
        var used = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        success(used);
        assertThat(data(used).propertyNames()).containsExactlyInAnyOrder("sessionId", "questionNumber", "questionVersionId",
                "timerEnabled", "percentages", "eliminatedOptions", "usedAt");
        assertThat(data(used).get("sessionId").asString()).isEqualTo(game.toString());
        assertThat(data(used).get("questionNumber").asInt()).isEqualTo(1);
        assertThat(data(used).get("timerEnabled").asBoolean()).isEqualTo(timed);
        assertThat(data(used).get("usedAt").asString()).isEqualTo(NOW.toString());
        assertThat(data(used).get("eliminatedOptions").isEmpty()).isTrue();
        var percentages = data(used).get("percentages");
        assertThat(percentages.propertyNames()).containsExactlyInAnyOrder("A", "B", "C", "D");
        assertThat(IntStream.range(0, 4).map(i -> percentages.get(List.of("A", "B", "C", "D").get(i)).asInt()).sum()).isEqualTo(100);
        for (String wrong : List.of("B", "C", "D")) assertThat(percentages.get("A").asInt()).isGreaterThan(percentages.get(wrong).asInt());
        assertThat(UUID.fromString(data(used).get("questionVersionId").asString())).isEqualTo(jdbc.queryForObject(
                "SELECT question_version_id FROM game_session_questions WHERE session_id=? AND question_number=1", UUID.class, game));
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_AUDIENCE_USES", "GAME_PRESENTATION_COMMANDS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        success(reload);
        assertThat(data(reload).get("audience").propertyNames()).containsExactlyInAnyOrder("used", "percentages");
        assertThat(data(reload).get("audience").get("used").asBoolean()).isTrue();
        assertThat(data(reload).get("audience").get("percentages")).isEqualTo(percentages);
        for (String field : List.of("timerEnabled", "answerStartedAt", "expiresAt")) {
            assertThat(data(reload).get(field)).isEqualTo(data(receipts[1]).get(field));
        }
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(used));
        assertThat(data(mvc.perform(postCommand(actor, game, "open-question", REQUEST, 1)).andExpect(status().isOk()).andReturn()))
                .isEqualTo(data(receipts[0]));
        assertThat(data(mvc.perform(postCommand(actor, game, "start-answering", START, 1)).andExpect(status().isOk()).andReturn()))
                .isEqualTo(data(receipts[1]));
        assertThat(snapshot()).isEqualTo(after);
        mvc.perform(answer(actor, game, new UUID(0, 5), 1, "A")).andExpect(status().isOk());
        mvc.perform(postCommand(actor, game, "open-question", new UUID(0, 6), 2)).andExpect(status().isOk());
        var next = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(next).get("questionNumber").asInt()).isEqualTo(2);
        assertThat(data(next).get("audience").get("used").asBoolean()).isTrue();
        assertThat(data(next).get("audience").get("percentages").isEmpty()).isTrue();
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(used));
    }

    @Test void anonymousCookieOnlyAndInvalidBearerCannotUseHelp() throws Exception {
        String path = PATH + "/" + new UUID(0, 999) + "/lifelines/ask-audience";
        var before = snapshot();
        failure(mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(command(HELP, 1)))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(post(path).cookie(new Cookie(cookies.refreshName(), "fixture-cookie"))
                .contentType(MediaType.APPLICATION_JSON).content(command(HELP, 1)))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        failure(mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer invalid-fixture")
                .contentType(MediaType.APPLICATION_JSON).content(command(HELP, 1)))
                .andExpect(status().isUnauthorized()).andReturn(), "INVALID_TOKEN");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void signedForeignAdminCannotReadOrReplayGuestOutcome() throws Exception {
        var owner = actor("GUEST"); var foreign = actor("ADMIN"); UUID game = create(owner, true);
        openAndStart(owner, game);
        mvc.perform(help(owner, game, HELP, 1)).andExpect(status().isOk());
        var before = snapshot();
        failure(mvc.perform(help(foreign, game, HELP, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        failure(mvc.perform(current(foreign, game)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked-account"})
    void persistedEligibilityChangesDenyReplayAndCurrentMetadata(String scenario) throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false); openAndStart(actor, game);
        mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk());
        if (scenario.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        var before = snapshot();
        String code = scenario.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN";
        int http = scenario.equals("revoked") ? 401 : 403;
        failure(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().is(http)).andReturn(), code);
        failure(mvc.perform(current(actor, game)).andExpect(status().is(http)).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void upgradedPlayerCanReplayWithCurrentAccountButOldGuestTokenCannotAccessOutcome() throws Exception {
        var guest = actor("GUEST"); UUID game = create(guest, false); openAndStart(guest, game);
        var original = mvc.perform(help(guest, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        var linked = new TransactionTemplate(transactions).execute(tx -> {
            var player = entities.find(Player.class, guest.playerId());
            var account = new Account("audience-linked@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
            entities.persist(account); player.linkAccount(account, NOW);
            entities.find(AuthSession.class, guest.familyId()).revoke(NOW);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), account.getId(), family.getId(), "Bearer " + accessTokens.issue(player, family).value());
        });
        var before = snapshot();
        failure(mvc.perform(help(guest, game, HELP, 1)).andExpect(status().isForbidden()).andReturn(), "FORBIDDEN");
        failure(mvc.perform(current(guest, game)).andExpect(status().isForbidden()).andReturn(), "FORBIDDEN");
        assertThat(data(mvc.perform(help(linked, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(original));
        assertThat(data(mvc.perform(current(linked, game)).andExpect(status().isOk()).andReturn()).get("audience").get("used").asBoolean()).isTrue();
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "bounds", "client-authority", "duplicate", "trailing", "quoted", "fractional", "bad-id"})
    void strictBindingRejectsInvalidOrClientControlledPayloadWithoutWrites(String scenario) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        String content = switch (scenario) {
            case "missing" -> "{}";
            case "bounds" -> command(HELP, 101);
            case "client-authority" -> command(HELP, 1).replace("}", ",\"excludedOptions\":[\"A\",\"B\"],\"timerEnabled\":false}");
            case "duplicate" -> command(HELP, 1).replace("}", ",\"questionNumber\":2}");
            case "trailing" -> command(HELP, 1) + " {}";
            case "quoted" -> command(HELP, 1).replace(":1}", ":\"1\"}");
            case "fractional" -> command(HELP, 1).replace(":1}", ":1.5}");
            case "bad-id" -> "{\"requestId\":\"not-a-uuid\",\"questionNumber\":1}";
            default -> throw new AssertionError(scenario);
        };
        var before = snapshot();
        var response = mvc.perform(help(actor, game, HELP, 1).content(content)).andExpect(status().isBadRequest()).andReturn();
        failure(response, List.of("missing", "bounds").contains(scenario) ? "VALIDATION_ERROR" : "INVALID_REQUEST");
        if (scenario.equals("missing")) assertThat(body(response).get("error").get("details").size()).isEqualTo(2);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void secondUseChangedQuestionAndSharedRequestActionsReturnSafeConflicts() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk());
        var before = snapshot();
        failure(mvc.perform(help(actor, game, new UUID(0, 4), 1)).andExpect(status().isConflict()).andReturn(), "GAME_LIFELINE_ALREADY_USED");
        failure(mvc.perform(help(actor, game, HELP, 2)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(help(actor, game, START, 1)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(answer(actor, game, HELP, 1, "A")).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void exactTimedExpiryRejectsUseAndReloadShowsNoConsumedLifeline() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true);
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='QUESTION_ACTIVE',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,answer_started_at=?,expires_at=? WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(35), timestamp.minusSeconds(25),
                timestamp.minusSeconds(30), timestamp, game);
        var before = snapshot();
        failure(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isConflict()).andReturn(), "GAME_ANSWER_EXPIRED");
        assertThat(snapshot()).isEqualTo(before);
        var reloaded = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(reloaded).get("phase").asString()).isEqualTo("FINISHED");
        assertThat(data(reloaded).get("audience").get("used").asBoolean()).isFalse();
        assertThat(data(reloaded).get("audience").get("percentages").isEmpty()).isTrue();
    }

    @Test void receiptFailureRollsBackOutcomeAndReturnsSafeConflict() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, false); openAndStart(actor, game);
        var before = snapshot();
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT test_http_audience_failure CHECK(action<>'ASK_AUDIENCE')");
        try {
            failure(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isConflict()).andReturn(), "CONCURRENT_MODIFICATION");
            assertThat(snapshot()).isEqualTo(before);
            assertThat(data(mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn()).get("audience").get("used").asBoolean()).isFalse();
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT test_http_audience_failure"); }
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void bothHelpOrdersReloadProjectedPollWithoutRewritingEitherReceipt(boolean timed, boolean audienceFirst) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, timed); var receipts = openAndStart(actor, game);
        var audienceReceipt = audienceFirst ? mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn() : null;
        UUID fiftyRequest = new UUID(0, 4);
        var fiftyReceipt = mvc.perform(postCommand(actor, game, "lifelines/fifty-fifty", fiftyRequest, 1)).andExpect(status().isOk()).andReturn();
        if (!audienceFirst) audienceReceipt = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        var before = snapshot();
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        success(reload);
        var projected = data(reload).get("audience").get("percentages");
        var original = data(audienceReceipt).get("percentages");
        var eliminated = data(fiftyReceipt).get("eliminatedOptions");
        var removed = new ArrayList<String>(); eliminated.forEach(label -> removed.add(label.asString()));
        String remaining = List.of("B", "C", "D").stream().filter(label -> !removed.contains(label)).findFirst().orElseThrow();
        int expectedCorrect = (100 * original.get("A").asInt() + original.get("A").asInt() + original.get(remaining).asInt() - 1)
                / (original.get("A").asInt() + original.get(remaining).asInt());
        assertThat(projected.get("A").asInt()).isEqualTo(expectedCorrect).isGreaterThanOrEqualTo(51);
        assertThat(projected.get(remaining).asInt()).isEqualTo(100 - expectedCorrect);
        for (String label : removed) assertThat(projected.get(label).asInt()).isZero();
        assertThat(data(reload).get("fiftyFifty").get("eliminatedOptions")).isEqualTo(eliminated);
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(audienceReceipt));
        assertThat(data(mvc.perform(postCommand(actor, game, "lifelines/fifty-fifty", fiftyRequest, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(fiftyReceipt));
        assertThat(data(mvc.perform(postCommand(actor, game, "start-answering", START, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(receipts[1]));
        assertThat(data(reload).get("expiresAt")).isEqualTo(data(receipts[1]).get("expiresAt"));
        assertThat(snapshot()).isEqualTo(before);
    }
}

package com.whoisthegambleking.backend.controller;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameLifecycleBatchService;
import com.whoisthegambleking.backend.service.GamePresentationService;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Local parity/replay and competing lifecycle boundaries; the shared test runner remains disabled. */
class GameLifecycleAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String PATH = "/api/game-sessions/";
    private static final UUID OPEN = new UUID(0, 1);
    private static final UUID START = new UUID(0, 2);
    private static final UUID ANSWER = new UUID(0, 3);
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameSessionRepository games;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameLifecycleBatchService batches;
    @Autowired private GamePresentationService presentation;
    private final List<Fixture> fixtures = new ArrayList<>();
    private final List<Long> questionIds = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private UUID ruleId;
    private long category;
    private long subcategory;

    private record Fixture(UUID id, PlayerPrincipal principal, String authorization, boolean timed, boolean idle, boolean started) {}

    @BeforeEach void committedCatalog() {
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F26_6_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F26_6_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F26_6_HTTP_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, timestamp(NOW), timestamp(NOW));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A',?,?,?,?)
                    """, version, question, tier, tier == 1 ? 1 : 4, category, subcategory,
                    tier == 1 ? "Current question" : "Future question hidden", "Private explanation " + tier,
                    "lifecycle_" + tier, "a".repeat(64), timestamp(NOW));
            selected.add(new QuestionSelectionCandidate(question, version, tier, tier == 1 ? 1 : 4,
                    subcategory, "lifecycle_" + tier));
        }
    }

    private OffsetDateTime timestamp(Instant at) { return OffsetDateTime.ofInstant(at, ZoneOffset.UTC); }

    // Backdated valid snapshots avoid changing the shared Clock or repeating creation/auth branch tests.
    private Fixture fixture(boolean timed, boolean idle, boolean started, Instant at) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Lifecycle guest", AvatarCode.AVATAR_01, NOW.minusSeconds(1000));
            entities.persist(player);
            var family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(1000), NOW.plusSeconds(3600));
            entities.persist(family);
            var game = new GameSession(player, entities.getReference(GameRuleSet.class, ruleId), timed,
                    UUID.randomUUID(), selected, NOW.minusSeconds(1000));
            games.insert(game);
            game.present(1, at, at.plusSeconds(10));
            commands.insert(new GamePresentationCommand(game, OPEN, GamePresentationAction.OPEN_QUESTION, at));
            if (started || idle) {
                game.startAnswering(at, timed ? at.plusSeconds(30) : null);
                commands.insert(new GamePresentationCommand(game, START, GamePresentationAction.START_ANSWERING, at));
            }
            if (idle) {
                var answer = new GameAnswer(game, "A", "A", GameAnswerOutcome.CORRECT, 100, 100, false, at.plusSeconds(5));
                answers.insert(answer); game.applyAnswer(answer); games.flush();
                commands.insert(new GamePresentationCommand(game, ANSWER, answer));
            }
            games.flush();
            var principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
            var fixture = new Fixture(game.getId(), principal, "Bearer " + accessTokens.issue(player, family).value(),
                    timed, idle, started || idle);
            fixtures.add(fixture); return fixture;
        });
    }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (var fixture : fixtures) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", fixture.id());
            jdbc.update("DELETE FROM game_answers WHERE session_id=?", fixture.id());
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,
                        guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id=?
                    """, fixture.id());
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", fixture.id());
            jdbc.update("DELETE FROM game_sessions WHERE id=?", fixture.id());
        }
        for (long question : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private MockHttpServletRequestBuilder current(Fixture fixture) {
        return get(PATH + fixture.id() + "/current-question").header(HttpHeaders.AUTHORIZATION, fixture.authorization());
    }

    private MockHttpServletRequestBuilder result(Fixture fixture, int number) {
        return get(PATH + fixture.id() + "/answers/" + number).header(HttpHeaders.AUTHORIZATION, fixture.authorization());
    }

    private MockHttpServletRequestBuilder command(Fixture fixture, String action, UUID request, int number) {
        return post(PATH + fixture.id() + "/" + action).header(HttpHeaders.AUTHORIZATION, fixture.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("requestId", request, "questionNumber", number)));
    }

    private MockHttpServletRequestBuilder submit(Fixture fixture) {
        return post(PATH + fixture.id() + "/answers").header(HttpHeaders.AUTHORIZATION, fixture.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                        Map.of("requestId", ANSWER, "questionNumber", 1, "selectedOption", "A")));
    }

    private Map<String, JsonNode> replays(Fixture fixture) throws Exception {
        var result = new LinkedHashMap<String, JsonNode>();
        result.put("open", data(mvc.perform(command(fixture, "open-question", OPEN, 1)).andExpect(status().isOk()).andReturn()));
        if (fixture.started()) {
            result.put("start", data(mvc.perform(command(fixture, "start-answering", START, 1)).andExpect(status().isOk()).andReturn()));
        }
        if (fixture.idle()) result.put("answer", data(mvc.perform(submit(fixture)).andExpect(status().isOk()).andReturn()));
        return result;
    }

    private Map<String, Object> businessState(Fixture fixture) {
        return jdbc.queryForMap("""
                SELECT rule_set_id,timer_enabled,phase,current_question_number,presented_at,presentation_expires_at,
                    answer_started_at,expires_at,score,guaranteed_score,last_answered_at,inactivity_expires_at,result,finished_at
                FROM game_sessions WHERE id=?
                """, fixture.id());
    }

    private void sameResponseExceptSession(JsonNode first, JsonNode second) {
        assertThat(second.propertyNames()).containsExactlyInAnyOrderElementsOf(first.propertyNames());
        for (String name : first.propertyNames()) {
            if (!name.equals("sessionId")) assertThat(second.get(name)).as(name).isEqualTo(first.get(name));
        }
    }

    private void safeCurrent(MvcResult response) throws Exception {
        assertThat(body(response).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(response).get("error").isNull()).isTrue();
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(response.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(response.getResponse().getContentAsString()).doesNotContain("correctOption", "Private explanation",
                "Future question hidden", "questionVersionId", "password", "authSessionId");
    }

    @ParameterizedTest @CsvSource({"true,false", "false,false", "true,true", "false,true"})
    void lazyAndScheduledProcessingHaveSamePersistedBusinessOutcomeAndKeepOriginalReplay(boolean timed, boolean idle) throws Exception {
        Instant at = NOW.minusSeconds(idle ? 200 : 60);
        var lazy = fixture(timed, idle, false, at);
        var scheduled = fixture(timed, idle, false, at);
        var beforeReplay = snapshot();
        var lazyReplay = replays(lazy); var scheduledReplay = replays(scheduled);
        assertThat(snapshot()).isEqualTo(beforeReplay);
        var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        var lazyCurrent = mvc.perform(current(lazy)).andExpect(status().isOk()).andReturn(); safeCurrent(lazyCurrent);
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        var scheduledCurrent = mvc.perform(current(scheduled)).andExpect(status().isOk()).andReturn(); safeCurrent(scheduledCurrent);
        sameResponseExceptSession(data(lazyCurrent), data(scheduledCurrent));
        assertThat(businessState(scheduled)).isEqualTo(businessState(lazy));
        boolean terminal = timed || idle;
        assertThat(data(lazyCurrent).get("phase").asString()).isEqualTo(terminal ? "FINISHED" : "QUESTION_ACTIVE");
        for (var fixture : List.of(lazy, scheduled)) {
            var saved = businessState(fixture);
            assertThat(saved.get("RESULT")).isEqualTo(idle ? "INACTIVITY" : timed ? "LOST" : null);
            assertThat(saved.get("SCORE")).isEqualTo(idle ? 100L : 0L);
            assertThat(saved.get("FINISHED_AT")).isEqualTo(idle ? timestamp(at.plusSeconds(125))
                    : timed ? timestamp(at.plusSeconds(40)) : null);
            assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, fixture.id()))
                    .isEqualTo(terminal ? null : fixture.principal().playerId());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, fixture.id()))
                    .isEqualTo(terminal ? 1 : 0);
        }
        var after = snapshot();
        assertThat(replays(lazy)).isEqualTo(lazyReplay); assertThat(replays(scheduled)).isEqualTo(scheduledReplay);
        for (var fixture : List.of(lazy, scheduled)) {
            var missing = mvc.perform(result(fixture, 2)).andExpect(status().isNotFound()).andReturn();
            assertThat(body(missing).get("error").get("errorCode").asString()).isEqualTo("GAME_ANSWER_NOT_FOUND");
            assertThat(missing.getResponse().getContentAsString()).doesNotContain("Private explanation", "Future question hidden");
            assertThat(data(mvc.perform(current(fixture)).andExpect(status().isOk()).andReturn()).get("timerEnabled").asBoolean()).isEqualTo(timed);
        }
        if (terminal) {
            var lazyAnswer = mvc.perform(result(lazy, 1)).andExpect(status().isOk()).andReturn();
            var scheduledAnswer = mvc.perform(result(scheduled, 1)).andExpect(status().isOk()).andReturn();
            sameResponseExceptSession(data(lazyAnswer), data(scheduledAnswer));
            assertThat(data(lazyAnswer).get("outcome").asString()).isEqualTo(idle ? "CORRECT" : "TIMEOUT");
            assertThat(data(lazyAnswer).get("phase").asString()).isEqualTo(idle ? "BETWEEN_QUESTIONS" : "FINISHED");
        }
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
        assertThat(snapshot()).isEqualTo(after);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"")).isEqualTo(history);
    }

    @Test void exactExpiredHttpAnswerAndBatchContendWithoutCreatingTwoFinalAnswers() throws Exception {
        var fixture = fixture(true, false, true, NOW.minusSeconds(30));
        var receipts = snapshot().get("GAME_PRESENTATION_COMMANDS");
        var outcomes = this.<Object>contend(fixture.principal().playerId(), List.of(
                () -> mvc.perform(submit(fixture)).andReturn(), () -> batches.runBatch()));
        var rejected = (MvcResult) outcomes.getFirst();
        assertThat(rejected.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(rejected).get("error").get("errorCode").asString())
                .isIn("GAME_ANSWER_EXPIRED", "GAME_SESSION_STATE_CONFLICT");
        assertThat(outcomes.get(1)).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        var row = jdbc.queryForMap("SELECT * FROM game_answers WHERE session_id=?", fixture.id());
        assertThat(row.get("OUTCOME")).isEqualTo("TIMEOUT"); assertThat(row.get("ANSWERED_AT")).isEqualTo(timestamp(NOW));
        assertThat(row.get("SELECTED_OPTION")).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, fixture.id())).isEqualTo(1);
        assertThat(snapshot().get("GAME_PRESENTATION_COMMANDS")).isEqualTo(receipts);
        assertThat(businessState(fixture).get("RESULT")).isEqualTo("LOST");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void nextOpenCannotBypassDueInactivityWhileCompetingWithBatch(boolean timed) throws Exception {
        var fixture = fixture(timed, true, true, NOW.minusSeconds(125));
        var before = snapshot();
        var outcomes = this.<Object>contend(fixture.principal().playerId(), List.of(
                () -> mvc.perform(command(fixture, "open-question", UUID.randomUUID(), 2)).andReturn(), () -> batches.runBatch()));
        var rejected = (MvcResult) outcomes.getFirst();
        assertThat(rejected.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(rejected).get("error").get("errorCode").asString()).isEqualTo("GAME_SESSION_STATE_CONFLICT");
        assertThat(outcomes.get(1)).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        assertThat(businessState(fixture).get("RESULT")).isEqualTo("INACTIVITY");
        assertThat(businessState(fixture).get("SCORE")).isEqualTo(100L);
        assertThat(businessState(fixture).get("FINISHED_AT")).isEqualTo(timestamp(NOW));
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!table.equals("GAME_SESSIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
    }

    @Test void longUntimedHttpAnswerSucceedsWhileSimultaneousBatchIsANoOp() throws Exception {
        var fixture = fixture(false, false, true, NOW.minusSeconds(500));
        var barrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var answer = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return mvc.perform(submit(fixture)).andReturn(); });
            var batch = executor.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return batches.runBatch(); });
            var response = answer.get(5, TimeUnit.SECONDS);
            assertThat(response.getResponse().getStatus()).isEqualTo(200);
            assertThat(data(response).get("outcome").asString()).isEqualTo("CORRECT");
            assertThat(data(response).get("expiresAt").isNull()).isTrue();
            assertThat(data(response).get("answeredAt").asString()).isEqualTo(NOW.toString());
            assertThat(batch.get(5, TimeUnit.SECONDS)).isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
            assertThat(businessState(fixture).get("PHASE")).isEqualTo("BETWEEN_QUESTIONS");
            assertThat(businessState(fixture).get("EXPIRES_AT")).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, fixture.id())).isEqualTo(1);
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void batchWaitingBehindFlushedLazyTimeoutRollbackRechecksAndCommitsOnlyOneNewAnswer() throws Exception {
        var fixture = fixture(true, false, false, NOW.minusSeconds(60));
        var flushed = new CountDownLatch(1); var release = new CountDownLatch(1);
        var rolledBackId = new AtomicReference<UUID>();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var lazy = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                presentation.current(fixture.principal(), fixture.id());
                rolledBackId.set(jdbc.queryForObject("SELECT id FROM game_answers WHERE session_id=?", UUID.class, fixture.id()));
                flushed.countDown(); waitFor(release); tx.setRollbackOnly();
            }));
            waitFor(flushed);
            var batch = executor.submit(() -> batches.runBatch());
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            release.countDown(); lazy.get(5, TimeUnit.SECONDS);
            assertThat(batch.get(5, TimeUnit.SECONDS)).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
            var answer = jdbc.queryForMap("SELECT * FROM game_answers WHERE session_id=?", fixture.id());
            assertThat(answer.get("ID")).isNotEqualTo(rolledBackId.get());
            assertThat(answer.get("OUTCOME")).isEqualTo("TIMEOUT");
            assertThat(answer.get("ANSWERED_AT")).isEqualTo(timestamp(NOW.minusSeconds(20)));
            assertThat(answer.get("RECORDED_AT")).isEqualTo(timestamp(NOW));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, fixture.id())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, fixture.id())).isEqualTo(1);
            var before = snapshot();
            safeCurrent(mvc.perform(current(fixture)).andExpect(status().isOk()).andReturn());
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void inactivitySessionSummaryMatchesLazyAndScheduledProcessingAndPreservesOriginalReplay(boolean timed) throws Exception {
        var lazy = fixture(timed, true, true, NOW.minusSeconds(125));
        var scheduled = fixture(timed, true, true, NOW.minusSeconds(125));
        var originalLazyReplay = replays(lazy); var originalScheduledReplay = replays(scheduled);
        var before = snapshot();
        var lazyResult = mvc.perform(get(PATH + lazy.id() + "/result").header(HttpHeaders.AUTHORIZATION, lazy.authorization()))
                .andExpect(status().isOk()).andReturn();
        safeCurrent(lazyResult);
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        var scheduledResult = mvc.perform(get(PATH + scheduled.id() + "/result").header(HttpHeaders.AUTHORIZATION, scheduled.authorization()))
                .andExpect(status().isOk()).andReturn();
        safeCurrent(scheduledResult);
        sameResponseExceptSession(data(lazyResult), data(scheduledResult));
        assertThat(businessState(scheduled)).isEqualTo(businessState(lazy));
        var value = data(lazyResult);
        assertThat(value.get("result").asString()).isEqualTo("INACTIVITY");
        assertThat(value.get("won").asBoolean()).isFalse();
        assertThat(value.get("timerEnabled").asBoolean()).isEqualTo(timed);
        assertThat(value.get("score").asLong()).isEqualTo(100);
        assertThat(value.get("guaranteedScore").asLong()).isEqualTo(100);
        assertThat(value.get("lastAnsweredAt").asString()).isEqualTo(NOW.minusSeconds(120).toString());
        assertThat(value.get("finishedAt").asString()).isEqualTo(NOW.toString());
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, lazy.id())).isNull();
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, scheduled.id())).isNull();
        assertThat(snapshot().get("GAME_ANSWERS")).isEqualTo(before.get("GAME_ANSWERS"));
        assertThat(snapshot().get("GAME_PRESENTATION_COMMANDS")).isEqualTo(before.get("GAME_PRESENTATION_COMMANDS"));
        var terminal = snapshot();
        assertThat(replays(lazy)).isEqualTo(originalLazyReplay);
        assertThat(replays(scheduled)).isEqualTo(originalScheduledReplay);
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
        assertThat(snapshot()).isEqualTo(terminal);
    }

}

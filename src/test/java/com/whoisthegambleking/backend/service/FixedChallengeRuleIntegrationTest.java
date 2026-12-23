package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleLevel;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import com.whoisthegambleking.backend.support.QuestionReportFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FixedChallengeRuleIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private FixedChallengeRuleService fixedRules;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameRuleRepository rules;
    @Autowired private QuestionImportService importer;
    @Autowired @Qualifier("fixedChallengeRuleRunner") private ApplicationRunner runner;

    private void importFixedBank() {
        var rows = new ArrayList<QuestionImportRequest>();
        for (int index = 0; index < 15; index++) {
            int tier = index / 5 + 1;
            rows.add(new QuestionImportRequest("Q_F57_FIXED_" + index, tier, (tier - 1) * 3 + 1,
                    "F57_FIXED", "SUB" + index, "VN", "Fixed rule fixture " + index,
                    Map.of("A", "Alpha", "B", "Beta", "C", "Gamma", "D", "Delta"),
                    "A", "Fixture explanation", "fixed.rule." + index));
        }
        assertThat(importer.importJson(json.writeValueAsBytes(rows), false, "fixed-rule-test").created()).isEqualTo(15);
    }

    private void removeFixedGames(UUID fixed) {
        for (String table : List.of("game_presentation_commands", "game_expert_panel_uses", "game_phone_friend_uses",
                "game_audience_uses", "game_fifty_fifty_uses", "game_answers")) {
            jdbc.update("DELETE FROM " + table + " WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", fixed);
        }
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                    presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                    last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE rule_set_id=?
                """, fixed);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", fixed);
        jdbc.update("DELETE FROM game_sessions WHERE rule_set_id=?", fixed);
    }

    private void removeFixedBank() {
        for (long category : jdbc.queryForList("SELECT id FROM categories WHERE code='F57_FIXED'", Long.class)) {
            for (long question : jdbc.queryForList("SELECT DISTINCT question_id FROM question_versions WHERE category_id=?", Long.class, category)) {
                jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
                jdbc.update("DELETE FROM questions WHERE id=?", question);
            }
            jdbc.update("DELETE FROM subcategories WHERE category_id=?", category);
            jdbc.update("DELETE FROM categories WHERE id=?", category);
        }
    }

    private MockHttpServletRequestBuilder gameCommand(String auth, UUID session, String action, Map<String, Object> payload) {
        return post("/api/game-sessions/" + session + "/" + action).header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
    }

    @Test
    void newGuestGamesUseTheFixedRuleForDefaultUntimedAndExplicitTimedPlay() throws Exception {
        UUID fixed = fixedRules.initialize();
        try {
            importFixedBank();
            for (boolean timed : List.of(false, true)) {
                var actor = guest();
                var request = new LinkedHashMap<String, Object>();
                request.put("requestId", new UUID(0, timed ? 2 : 1));
                if (timed) request.put("timerEnabled", true);
                var created = mvc.perform(post("/api/game-sessions").header(HttpHeaders.AUTHORIZATION, bearer(actor))
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
                        .andExpect(status().isCreated()).andReturn();
                var result = data(created);
                assertThat(result.get("ruleSetId").asString()).isEqualTo(fixed.toString());
                assertThat(result.get("questionCount").asInt()).isEqualTo(15);
                assertThat(result.get("timerEnabled").asBoolean()).isEqualTo(timed);
                var session = UUID.fromString(result.get("sessionId").asString());
                assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_sessions WHERE id=?", UUID.class, session)).isEqualTo(fixed);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions WHERE session_id=?", Integer.class, session)).isEqualTo(15);
            }
        } finally {
            removeFixedGames(fixed);
            removeFixedBank();
        }
    }


    @ParameterizedTest @CsvSource({
            "true,15,A,150000,22000,WON", "false,15,A,150000,22000,WON",
            "true,10,B,2000,2000,LOST", "false,11,B,22000,22000,LOST"
    })
    void fixedRunSettlesExactLadderAndSafetyBoundariesAndKeepsOriginalReceipts(boolean timed, int lastQuestion,
            String lastOption, long finalScore, long finalGuarantee, String expectedResult) throws Exception {
        UUID fixed = fixedRules.initialize();
        try {
            importFixedBank();
            String auth = bearer(guest());
            var createPayload = new LinkedHashMap<String, Object>();
            createPayload.put("requestId", new UUID(0, 9000));
            if (timed) createPayload.put("timerEnabled", true);
            var created = mvc.perform(post("/api/game-sessions").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(createPayload)))
                    .andExpect(status().isCreated()).andReturn();
            var creation = data(created);
            UUID session = UUID.fromString(creation.get("sessionId").asString());
            String base = "/api/game-sessions/" + session;
            assertThat(creation.get("ruleSetId").asString()).isEqualTo(fixed.toString());
            assertThat(creation.get("timerEnabled").asBoolean()).isEqualTo(timed);
            assertThat(creation.get("questionCount").asInt()).isEqualTo(15);
            long[] totals = {200, 400, 600, 1000, 2000, 3000, 6000, 10000, 14000, 22000,
                    30000, 40000, 60000, 85000, 150000};
            JsonNode firstOpen = null;
            JsonNode firstStart = null;
            JsonNode firstAnswer = null;
            for (int number = 1; number <= lastQuestion; number++) {
                var opened = data(mvc.perform(gameCommand(auth, session, "open-question", Map.of(
                        "requestId", new UUID(0, number * 10), "questionNumber", number)))
                        .andExpect(status().isOk()).andReturn());
                var started = data(mvc.perform(gameCommand(auth, session, "start-answering", Map.of(
                        "requestId", new UUID(0, number * 10 + 1), "questionNumber", number)))
                        .andExpect(status().isOk()).andReturn());
                if (timed) {
                    int seconds = number <= 5 ? 30 : number <= 10 ? 45 : 60;
                    assertThat(java.time.Instant.parse(started.get("expiresAt").asString())).isEqualTo(NOW.plusSeconds(seconds));
                } else {
                    assertThat(started.get("expiresAt").isNull()).isTrue();
                }
                if (number == 1 || number == 6 || number == 11) {
                    var reloaded = data(mvc.perform(get(base + "/current-question").header(HttpHeaders.AUTHORIZATION, auth))
                            .andExpect(status().isOk()).andReturn());
                    assertThat(reloaded.get("phase").asString()).isEqualTo("QUESTION_ACTIVE");
                    assertThat(reloaded.get("timerEnabled").asBoolean()).isEqualTo(timed);
                    assertThat(reloaded.get("expiresAt")).isEqualTo(started.get("expiresAt"));
                    assertThat(reloaded.get("answerStartedAt")).isEqualTo(started.get("answerStartedAt"));
                }
                String option = number == lastQuestion ? lastOption : "A";
                boolean correct = option.equals("A");
                boolean terminal = number == lastQuestion;
                var answered = data(mvc.perform(gameCommand(auth, session, "answers", Map.of(
                        "requestId", new UUID(0, number * 10 + 2), "questionNumber", number, "selectedOption", option)))
                        .andExpect(status().isOk()).andReturn());
                long guarantee = number >= 10 ? 22000 : number >= 5 ? 2000 : 0;
                assertThat(answered.get("score").asLong()).isEqualTo(correct ? totals[number - 1] : finalScore);
                assertThat(answered.get("guaranteedScore").asLong()).isEqualTo(correct ? guarantee : finalGuarantee);
                assertThat(answered.get("phase").asString()).isEqualTo(terminal ? "FINISHED" : "BETWEEN_QUESTIONS");
                assertThat(answered.get("outcome").asString()).isEqualTo(correct ? "CORRECT" : "WRONG");
                assertThat(answered.get("won").asBoolean()).isEqualTo(terminal && expectedResult.equals("WON"));
                assertThat(answered.get("timerEnabled").asBoolean()).isEqualTo(timed);
                assertThat(answered.get("expiresAt")).isEqualTo(started.get("expiresAt"));
                if (number == 1) {
                    firstOpen = opened;
                    firstStart = started;
                    firstAnswer = answered;
                }
            }
            var result = data(mvc.perform(get(base + "/result").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn());
            assertThat(result.get("result").asString()).isEqualTo(expectedResult);
            assertThat(result.get("won").asBoolean()).isEqualTo(expectedResult.equals("WON"));
            assertThat(result.get("score").asLong()).isEqualTo(finalScore);
            assertThat(result.get("guaranteedScore").asLong()).isEqualTo(finalGuarantee);
            assertThat(result.get("ruleSetId").asString()).isEqualTo(fixed.toString());
            assertThat(result.get("timerEnabled").asBoolean()).isEqualTo(timed);
            assertThat(jdbc.queryForObject("SELECT score FROM game_sessions WHERE id=?", Long.class, session)).isEqualTo(finalScore);
            assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, session)).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, session))
                    .isEqualTo(lastQuestion);
            var settled = snapshot();
            assertThat(data(mvc.perform(post("/api/game-sessions").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(createPayload)))
                    .andExpect(status().isCreated()).andReturn())).isEqualTo(creation);
            assertThat(data(mvc.perform(gameCommand(auth, session, "open-question", Map.of(
                    "requestId", new UUID(0, 10), "questionNumber", 1))).andExpect(status().isOk()).andReturn())).isEqualTo(firstOpen);
            assertThat(data(mvc.perform(gameCommand(auth, session, "start-answering", Map.of(
                    "requestId", new UUID(0, 11), "questionNumber", 1))).andExpect(status().isOk()).andReturn())).isEqualTo(firstStart);
            assertThat(data(mvc.perform(gameCommand(auth, session, "answers", Map.of(
                    "requestId", new UUID(0, 12), "questionNumber", 1, "selectedOption", "A")))
                    .andExpect(status().isOk()).andReturn())).isEqualTo(firstAnswer);
            assertThat(data(mvc.perform(get(base + "/answers/1").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn())).isEqualTo(firstAnswer);
            var eligibility = data(mvc.perform(get(base + "/lifelines").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn());
            assertThat(eligibility.get("phase").asString()).isEqualTo("FINISHED");
            for (var lifeline : eligibility.get("lifelines")) assertThat(lifeline.get("eligible").asBoolean()).isFalse();
            assertThat(data(mvc.perform(get(base + "/rules").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn()).get("rules").get("ruleSetId").asString()).isEqualTo(fixed.toString());
            assertThat(snapshot()).isEqualTo(settled);
        } finally {
            removeFixedGames(fixed);
            removeFixedBank();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void fixedExpertsUnlockOnlyAfterFiveCorrectAnswersAndPersistAcrossReplayAndReload(boolean timed) throws Exception {
        UUID fixed = fixedRules.initialize();
        var advisorIds = new ArrayList<UUID>();
        var contentIds = new ArrayList<UUID>();
        UUID reviewer = null;
        try {
            importFixedBank();
            String auth = bearer(guest());
            var created = mvc.perform(post("/api/game-sessions").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                            Map.of("requestId", new UUID(0, 1), "timerEnabled", timed))))
                    .andExpect(status().isCreated()).andReturn();
            UUID session = UUID.fromString(data(created).get("sessionId").asString());
            UUID helpRequest = new UUID(0, 5000);
            for (int number = 1; number <= 6; number++) {
                mvc.perform(gameCommand(auth, session, "open-question", Map.of(
                        "requestId", new UUID(0, number * 10), "questionNumber", number))).andExpect(status().isOk());
                mvc.perform(gameCommand(auth, session, "start-answering", Map.of(
                        "requestId", new UUID(0, number * 10 + 1), "questionNumber", number))).andExpect(status().isOk());
                if (number == 5 || number == 6) {
                    var eligibility = data(mvc.perform(get("/api/game-sessions/" + session + "/lifelines")
                            .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
                    assertThat(eligibility.get("timerEnabled").asBoolean()).isEqualTo(timed);
                    assertThat(eligibility.get("lifelines").get(3).get("unlocked").asBoolean()).isEqualTo(number == 6);
                    assertThat(eligibility.get("lifelines").get(3).get("eligible").asBoolean()).isEqualTo(number == 6);
                    assertThat(eligibility.toString()).doesNotContain("correctOption", "questionText", "explanation", "experts");
                }
                if (number == 5) {
                    var before = snapshot();
                    mvc.perform(gameCommand(auth, session, "lifelines/ask-experts", Map.of(
                            "requestId", helpRequest, "questionNumber", 5)))
                            .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("GAME_LIFELINE_LOCKED"));
                    assertThat(snapshot()).isEqualTo(before);
                }
                if (number <= 5) {
                    var answered = mvc.perform(gameCommand(auth, session, "answers", Map.of(
                            "requestId", new UUID(0, number * 10 + 2), "questionNumber", number, "selectedOption", "A")))
                            .andExpect(status().isOk()).andReturn();
                    assertThat(data(answered).get("outcome").asString()).isEqualTo("CORRECT");
                    if (number == 5) {
                        assertThat(data(answered).get("guaranteedScore").asLong()).isEqualTo(2000L);
                        var eligibility = data(mvc.perform(get("/api/game-sessions/" + session + "/lifelines")
                                .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
                        assertThat(eligibility.get("phase").asString()).isEqualTo("BETWEEN_QUESTIONS");
                        assertThat(eligibility.get("lifelines").get(3).get("unlocked").asBoolean()).isTrue();
                        assertThat(eligibility.get("lifelines").get(3).get("eligible").asBoolean()).isFalse();
                    }
                }
            }
            var current = mvc.perform(get("/api/game-sessions/" + session + "/current-question")
                    .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn();
            assertThat(data(current).get("questionNumber").asInt()).isEqualTo(6);
            String deadline = timed ? data(current).get("expiresAt").asString() : null;
            UUID version = jdbc.queryForObject("SELECT question_version_id FROM game_session_questions WHERE session_id=? AND question_number=6",
                    UUID.class, session);
            reviewer = new TransactionTemplate(transactions).execute(tx -> {
                var admin = new Account("fixed-expert-review@example.test", "fixture-hash", AccountRole.ADMIN, NOW);
                entities.persist(admin);
                for (int position = 1; position <= 3; position++) {
                    var advisor = new Advisor("Fixed expert " + position, NOW);
                    entities.persist(advisor); advisorIds.add(advisor.getId());
                    for (String option : List.of("A", "B", "C", "D")) {
                        var response = new AdvisorResponse(advisor, entities.getReference(QuestionVersion.class, version),
                                AdvisorResponseRole.ASK_EXPERTS, option, "Approved fixed suggestion " + option, NOW);
                        response.approve(admin, NOW); entities.persist(response); contentIds.add(response.getId());
                    }
                }
                return admin.getId();
            });
            // Reuse the rejected requestId: denial must not have created a receipt at question 5.
            var payload = Map.<String, Object>of("requestId", helpRequest, "questionNumber", 6);
            var accepted = mvc.perform(gameCommand(auth, session, "lifelines/ask-experts", payload))
                    .andExpect(status().isOk()).andReturn();
            var panel = data(accepted);
            var members = new ArrayList<String>();
            int correct = 0;
            for (var expert : panel.get("experts")) {
                members.add(expert.get("advisorId").asString());
                if (expert.get("suggestedOption").asString().equals("A")) correct++;
            }
            assertThat(members).hasSize(3).doesNotHaveDuplicates();
            assertThat(correct).isEqualTo(2);
            if (timed) assertThat(java.time.Instant.parse(panel.get("expiresAt").asString()))
                    .isEqualTo(java.time.Instant.parse(deadline).plusSeconds(60));
            else assertThat(panel.get("expiresAt").isNull()).isTrue();
            var saved = snapshot();
            var replay = mvc.perform(gameCommand(auth, session, "lifelines/ask-experts", payload))
                    .andExpect(status().isOk()).andReturn();
            assertThat(data(replay)).isEqualTo(panel);
            var reloaded = mvc.perform(get("/api/game-sessions/" + session + "/current-question")
                    .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn();
            assertThat(data(reloaded).get("expertPanel").get("used").asBoolean()).isTrue();
            assertThat(data(reloaded).get("expertPanel").get("panel")).isEqualTo(panel);
            var eligibility = data(mvc.perform(get("/api/game-sessions/" + session + "/lifelines")
                    .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
            assertThat(eligibility.get("lifelines").get(3).get("used").asBoolean()).isTrue();
            assertThat(eligibility.get("lifelines").get(3).get("unlocked").asBoolean()).isTrue();
            assertThat(eligibility.get("lifelines").get(3).get("eligible").asBoolean()).isFalse();
            if (timed) assertThat(eligibility.get("expiresAt").asString()).isEqualTo(panel.get("expiresAt").asString());
            else assertThat(eligibility.get("expiresAt").isNull()).isTrue();
            mvc.perform(gameCommand(auth, session, "lifelines/ask-experts", Map.of(
                    "requestId", new UUID(0, 5001), "questionNumber", 6)))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("GAME_LIFELINE_ALREADY_USED"));
            assertThat(snapshot()).isEqualTo(saved);
        } finally {
            removeFixedGames(fixed);
            for (UUID id : contentIds) jdbc.update("DELETE FROM advisor_responses WHERE id=?", id);
            for (UUID id : advisorIds) jdbc.update("DELETE FROM advisors WHERE id=?", id);
            if (reviewer != null) jdbc.update("DELETE FROM accounts WHERE id=?", reviewer);
            removeFixedBank();
        }
    }

    @Test
    void playerPreviewAndOwnedLegacyRulesKeepVersionsSafeAndRejectForeignOrRevokedReaders() throws Exception {
        UUID fixed = fixedRules.initialize();
        UUID legacy = null;
        try {
            importFixedBank();
            var owner = guest();
            String auth = bearer(owner);
            var previewResult = mvc.perform(get("/api/game-rules/current").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn();
            assertThat(previewResult.getResponse().getHeader("Cache-Control")).contains("no-store");
            var preview = data(previewResult);
            assertThat(preview.get("rules").get("ruleSetId").asString()).isEqualTo(fixed.toString());
            assertThat(preview.get("rules").get("levels").size()).isEqualTo(15);
            assertThat(preview.get("rules").get("levels").get(14).get("score").asLong()).isEqualTo(150000);
            assertThat(preview.get("lifelines").get(3).get("unlockQuestionNumber").asInt()).isEqualTo(6);
            assertThat(preview.get("payouts").get("correctAnswer").asString()).isEqualTo("LEVEL_TOTAL");
            assertThat(preview.toString()).doesNotContain("systemKey", "correctOption", "questionText", "explanation");

            legacy = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 37),
                    new GameRuleRequest.Tier(1, 49), new GameRuleRequest.Tier(0, 61)),
                    List.of(new GameRuleRequest.Level(123L, true), new GameRuleRequest.Level(456L, false)),
                    12, 900, true, true, true));
            jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'",
                    legacy, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
            var created = mvc.perform(post("/api/game-sessions").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("requestId", new UUID(0, 701)))))
                    .andExpect(status().isCreated()).andReturn();
            UUID session = UUID.fromString(data(created).get("sessionId").asString());
            fixedRules.initialize();
            String base = "/api/game-sessions/" + session;
            var savedResult = mvc.perform(get(base + "/rules").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn();
            assertThat(savedResult.getResponse().getHeader("Cache-Control")).contains("no-store");
            var saved = data(savedResult);
            assertThat(saved.get("rules").get("ruleSetId").asString()).isEqualTo(legacy.toString());
            assertThat(saved.get("rules").get("levels").size()).isEqualTo(2);
            assertThat(saved.get("rules").get("levels").get(0).get("score").asLong()).isEqualTo(123);
            assertThat(saved.get("rules").get("tiers").get(0).get("answerSeconds").asInt()).isEqualTo(37);
            assertThat(saved.get("lifelines").get(3).get("unlockQuestionNumber").asInt()).isEqualTo(1);
            var createdState = data(mvc.perform(get(base + "/lifelines").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn());
            assertThat(createdState.get("questionNumber").isNull()).isTrue();
            for (var lifeline : createdState.get("lifelines")) {
                assertThat(lifeline.get("unlocked").asBoolean()).isTrue();
                assertThat(lifeline.get("eligible").asBoolean()).isFalse();
            }
            mvc.perform(gameCommand(auth, session, "abandon", Map.of("requestId", new UUID(0, 702)))).andExpect(status().isOk());
            assertThat(data(mvc.perform(get(base + "/rules").header(HttpHeaders.AUTHORIZATION, auth))
                    .andExpect(status().isOk()).andReturn())).isEqualTo(saved);

            String foreign = bearer(guest());
            var beforeDenied = snapshot();
            for (String path : List.of(base + "/rules", base + "/lifelines")) {
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, foreign)).andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.error.errorCode").value("GAME_SESSION_NOT_FOUND"));
                mvc.perform(get(path.replace(session.toString(), new UUID(0, 999).toString()))
                        .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.error.errorCode").value("GAME_SESSION_NOT_FOUND"));
            }
            assertThat(snapshot()).isEqualTo(beforeDenied);
            for (String path : List.of("/api/game-rules/current", base + "/rules", base + "/lifelines")) {
                mvc.perform(get(path)).andExpect(status().isUnauthorized());
            }
            jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE player_id=?",
                    OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC), UUID.fromString(decoder.decode(data(owner).get("accessToken").asString()).getSubject()));
            for (String path : List.of("/api/game-rules/current", base + "/rules", base + "/lifelines")) {
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.error.errorCode").value("UNAUTHENTICATED"));
            }
        } finally {
            if (legacy != null) removeFixedGames(legacy);
            removeFixedGames(fixed);
            removeFixedBank();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void lifelineReloadReconcilesPresentationAndRetainsUsageWithoutExtendingOrInventingDeadlines(boolean timed) throws Exception {
        UUID fixed = fixedRules.initialize();
        try {
            importFixedBank();
            String auth = bearer(guest());
            var created = mvc.perform(post("/api/game-sessions").header(HttpHeaders.AUTHORIZATION, auth)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                            Map.of("requestId", new UUID(0, 801), "timerEnabled", timed))))
                    .andExpect(status().isCreated()).andReturn();
            UUID session = UUID.fromString(data(created).get("sessionId").asString());
            String path = "/api/game-sessions/" + session + "/lifelines";
            mvc.perform(gameCommand(auth, session, "open-question", Map.of("requestId", new UUID(0, 802), "questionNumber", 1)))
                    .andExpect(status().isOk());
            var presenting = data(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
            assertThat(presenting.get("phase").asString()).isEqualTo("PRESENTING");
            for (var lifeline : presenting.get("lifelines")) assertThat(lifeline.get("eligible").asBoolean()).isFalse();
            jdbc.update("UPDATE game_sessions SET created_at=?,presented_at=?,presentation_expires_at=? WHERE id=?",
                    OffsetDateTime.ofInstant(NOW.minusSeconds(10), ZoneOffset.UTC),
                    OffsetDateTime.ofInstant(NOW.minusSeconds(10), ZoneOffset.UTC), OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC), session);
            var active = data(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
            assertThat(active.get("phase").asString()).isEqualTo("QUESTION_ACTIVE");
            assertThat(active.get("lifelines").get(0).get("eligible").asBoolean()).isTrue();
            if (timed) assertThat(java.time.Instant.parse(active.get("expiresAt").asString())).isEqualTo(NOW.plusSeconds(30));
            else assertThat(active.get("expiresAt").isNull()).isTrue();
            mvc.perform(gameCommand(auth, session, "lifelines/fifty-fifty", Map.of("requestId", new UUID(0, 803), "questionNumber", 1)))
                    .andExpect(status().isOk());
            var beforeReload = snapshot();
            var used = data(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
            assertThat(used.get("lifelines").get(0).get("used").asBoolean()).isTrue();
            assertThat(used.get("lifelines").get(0).get("eligible").asBoolean()).isFalse();
            assertThat(used.get("expiresAt")).isEqualTo(active.get("expiresAt"));
            assertThat(snapshot()).isEqualTo(beforeReload);
            if (timed) {
                jdbc.update("UPDATE game_sessions SET answer_started_at=?,expires_at=? WHERE id=?",
                        OffsetDateTime.ofInstant(NOW.minusSeconds(1), ZoneOffset.UTC), OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC), session);
            } else {
                var old = OffsetDateTime.ofInstant(NOW.minusSeconds(172800), ZoneOffset.UTC);
                jdbc.update("UPDATE game_sessions SET created_at=?,presented_at=?,presentation_expires_at=?,answer_started_at=? WHERE id=?",
                        old.minusSeconds(10), old.minusSeconds(10), old, old, session);
            }
            var reconciled = data(mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk()).andReturn());
            assertThat(reconciled.get("phase").asString()).isEqualTo(timed ? "FINISHED" : "QUESTION_ACTIVE");
            assertThat(reconciled.get("lifelines").get(1).get("eligible").asBoolean()).isEqualTo(!timed);
            assertThat(reconciled.get("lifelines").get(0).get("used").asBoolean()).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, session))
                    .isEqualTo(timed ? 1 : 0);
        } finally {
            removeFixedGames(fixed);
            removeFixedBank();
        }
    }

    @Test
    void startupRunnerPersistsTheCompleteRuleAndRepeatLeavesAllRowsUnchanged() throws Exception {
        var initial = snapshot();
        runner.run(null);
        var id = jdbc.queryForObject("SELECT rule_set_id FROM game_rule_activations WHERE mode='CHALLENGE'", UUID.class);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var rule = rules.findById(id).orElseThrow();
            assertThat(rule.getSystemKey()).isEqualTo(FixedChallengeRuleService.SYSTEM_KEY);
            assertThat(rule.getId().version()).isEqualTo(7);
            assertThat(rule.getCreatedAt()).isEqualTo(NOW);
            assertThat(rule.getLevels()).hasSize(15).filteredOn(GameRuleLevel::isGuaranteed)
                    .extracting(GameRuleLevel::getScore).containsExactly(2000L, 22000L);
            assertThat(rule.getTiers()).hasSize(3);
            assertThat(rule.isDefaultTimerEnabled()).isFalse();
        });
        var before = snapshot();
        for (String table : initial.keySet()) {
            if (!List.of("GAME_RULE_SETS", "GAME_RULE_TIERS", "GAME_RULE_LEVELS", "GAME_RULE_ACTIVATIONS").contains(table)) {
                assertThat(before.get(table)).isEqualTo(initial.get(table));
            }
        }
        runner.run(null);
        assertThat(fixedRules.initialize()).isEqualTo(id);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_rule_sets", Integer.class)).isEqualTo(1);
    }

    @Test
    void replacingLegacyActivationPreservesOldRulesSessionsQuestionsAndCommandReceipts() {
        var legacy = QuestionReportFixtures.seed(jdbc);
        try {
            jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=1 WHERE mode='CHALLENGE'",
                    legacy.rule(), OffsetDateTime.ofInstant(NOW.minusSeconds(10), ZoneOffset.UTC));
            var before = snapshot();
            var id = fixedRules.initialize();
            assertThat(id).isNotEqualTo(legacy.rule());
            assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_sessions WHERE id=?", UUID.class, legacy.game()))
                    .isEqualTo(legacy.rule());
            var after = snapshot();
            for (String table : before.keySet()) {
                if (List.of("GAME_RULE_SETS", "GAME_RULE_TIERS", "GAME_RULE_LEVELS").contains(table)) {
                    assertThat(after.get(table)).containsAll(before.get(table));
                } else if (!table.equals("GAME_RULE_ACTIVATIONS")) {
                    assertThat(after.get(table)).isEqualTo(before.get(table));
                }
            }
            assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_rule_activations", UUID.class)).isEqualTo(id);
            assertThat(jdbc.queryForObject("SELECT revision FROM game_rule_activations", Long.class)).isEqualTo(2L);
        } finally {
            jdbc.update("UPDATE game_rule_activations SET rule_set_id=NULL,activated_at=NULL,revision=0 WHERE rule_set_id=?", legacy.rule());
            legacy.remove(jdbc);
        }
    }

    @Test
    void failedActivationRollsBackTheWholeProvisioningTransaction() {
        jdbc.execute("ALTER TABLE game_rule_activations ADD CONSTRAINT ck_fixed_test CHECK (rule_set_id IS NULL)");
        try {
            var before = snapshot();
            assertThatThrownBy(fixedRules::initialize).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE game_rule_activations DROP CONSTRAINT ck_fixed_test");
        }
        assertThat(fixedRules.initialize()).isNotNull();
    }
}

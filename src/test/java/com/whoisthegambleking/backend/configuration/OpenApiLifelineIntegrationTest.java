package com.whoisthegambleking.backend.configuration;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AudioAdministrationSupport;
import com.whoisthegambleking.backend.support.AudioStorageFixtures;
import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generator/HTTP contract correspondence; existing suites retain lifeline policy and concurrency matrices. */
class OpenApiLifelineIntegrationTest extends AudioAdministrationSupport {
    private static final String BASE = "/api/game-sessions";
    private static final String PREFIX = BASE + "/{sessionId}/lifelines/";
    @Autowired private GameRuleVersionService versions;
    private UUID ruleId;
    private UUID reviewer;
    private UUID policy;
    private long category;
    private long subcategory;
    private final List<UUID> advisors = new ArrayList<>();
    private final List<UUID> responses = new ArrayList<>();
    private final List<UUID> assets = new ArrayList<>();
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

    @BeforeEach void savedQuestionApprovedTextAndAudio() {
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, 86400, true, true, true));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", ruleId, timestamp);
        jdbc.update("INSERT INTO categories(code) VALUES ('F41_LIFELINE_DOCS')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F41_LIFELINE_DOCS'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'DOCS')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        UUID firstVersion = null;
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F41_LIFELINE_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            if (tier == 1) firstVersion = version;
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A','Private lifeline explanation',?,?,?)
                    """, version, question, tier, tier == 1 ? 1 : 4, category, subcategory,
                    "Private lifeline fixture " + tier, "f41_lifeline_docs_" + tier, "a".repeat(64), timestamp);
        }
        UUID savedVersion = firstVersion;
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var admin = new Account("lifeline-doc-review@example.invalid", "fixture-hash", AccountRole.ADMIN, NOW);
            entities.persist(admin); reviewer = admin.getId();
            var uploadPolicy = new AudioUploadPolicy(20971520, admin, NOW);
            entities.persist(uploadPolicy); policy = uploadPolicy.getId();
            for (int index = 0; index < 4; index++) {
                var advisor = new Advisor("Fixture advisor " + index, NOW);
                entities.persist(advisor); advisors.add(advisor.getId());
                var role = index == 0 ? AdvisorResponseRole.PHONE_A_FRIEND : AdvisorResponseRole.ASK_EXPERTS;
                // The tier-1 panel always suggests A; phone has approved content for every possible outcome.
                for (String option : index == 0 ? List.of("A", "B", "C", "D") : List.of("A")) {
                    var response = new AdvisorResponse(advisor, entities.getReference(QuestionVersion.class, savedVersion),
                            role, option, "Private approved fixture " + option, NOW);
                    response.approve(admin, NOW); entities.persist(response); responses.add(response.getId());
                    var asset = new AudioAsset(response, uploadPolicy, 1024, 20971520, 1000, "a".repeat(64), admin, NOW);
                    asset.approve(admin, NOW); entities.persist(asset); assets.add(asset.getId());
                    entities.persist(new AudioAssetLocation(asset, AudioStorageFixtures.ENDPOINT, AudioStorageFixtures.BUCKET));
                    var publication = new AudioPublication(response, admin, NOW);
                    publication.publish(asset, admin, NOW); entities.persist(publication);
                }
            }
        });
        when(audioStorage.presignPlayback(any(), any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://audio.example.invalid/fixture-only"), Map.of("X-Fixture", List.of("one", "two")), call.getArgument(1)));
    }

    @AfterEach void removeOnlyOwnFixtures() {
        for (String table : List.of("game_presentation_commands", "game_expert_panel_uses", "game_phone_friend_uses",
                "game_audience_uses", "game_fifty_fifty_uses", "game_answers")) {
            jdbc.update("DELETE FROM " + table + " WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", ruleId);
        }
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,
                    answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,
                    result=NULL,finished_at=NULL WHERE rule_set_id=?
                """, ruleId);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", ruleId);
        jdbc.update("DELETE FROM game_sessions WHERE rule_set_id=?", ruleId);
        for (UUID response : responses) jdbc.update("DELETE FROM audio_publications WHERE id=?", response);
        for (UUID asset : assets) {
            jdbc.update("DELETE FROM audio_asset_locations WHERE id=?", asset);
            jdbc.update("DELETE FROM audio_assets WHERE id=?", asset);
        }
        for (UUID response : responses) jdbc.update("DELETE FROM advisor_responses WHERE id=?", response);
        if (policy != null) jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", policy);
        for (UUID advisor : advisors) jdbc.update("DELETE FROM advisors WHERE id=?", advisor);
        if (reviewer != null) jdbc.update("DELETE FROM accounts WHERE id=?", reviewer);
        jdbc.update("DELETE FROM question_versions WHERE category_id=?", category);
        jdbc.update("DELETE FROM questions WHERE source_id IN ('F41_LIFELINE_1','F41_LIFELINE_2')");
        jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }

    private JsonNode operation(JsonNode spec, String route, boolean audio) {
        return spec.get("paths").get(PREFIX + route).get(audio ? "get" : "post");
    }

    private Map<String, Object> intent(int question) { return Map.of("requestId", UUID.randomUUID(), "questionNumber", question); }

    private MvcResult command(String auth, String session, String suffix, Map<String, Object> payload) throws Exception {
        return mvc.perform(post(BASE + (session == null ? "" : "/" + session + suffix)).header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload))).andReturn();
    }

    private MvcResult read(String auth, String session, String suffix) throws Exception {
        return mvc.perform(get(BASE + "/" + session + suffix).header(HttpHeaders.AUTHORIZATION, auth)).andReturn();
    }

    private String active(String auth, boolean timed) throws Exception {
        var created = command(auth, null, "", Map.of("requestId", UUID.randomUUID(), "timerEnabled", timed));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String session = data(created).get("sessionId").asString();
        assertThat(command(auth, session, "/open-question", intent(1)).getResponse().getStatus()).isEqualTo(200);
        assertThat(command(auth, session, "/start-answering", intent(1)).getResponse().getStatus()).isEqualTo(200);
        return session;
    }

    private void matches(JsonNode spec, String route, boolean audio, String schemaName, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(200);
        var success = operation(spec, route, audio).get("responses").get("200");
        assertThat(success.get("content").propertyNames()).containsExactly("application/json");
        assertThat(success.get("content").get("application/json").get("schema").get("$ref").asString())
                .isEqualTo("#/components/schemas/ApiResponse" + schemaName);
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
        var schema = spec.get("components").get("schemas").get(schemaName);
        shape(schema, data(actual));
        assertThat(actual.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(actual.getResponse().getHeaders("Set-Cookie")).isEmpty();
        assertThat(body(actual).toString()).doesNotContain("correctOption", "correctAnswer", "explanation", "Private lifeline explanation");
    }

    private void shape(JsonNode schema, JsonNode value) {
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
        assertThat(schema.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(value.propertyNames());
        for (String field : value.propertyNames()) if (value.get(field).isNull()) {
            assertThat(schema.get("properties").get(field).get("anyOf"))
                    .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
        }
    }

    @Test void sixOperationsDocumentBearerActualStatusesStrictInputAndAudioErrorDifferences() throws Exception {
        var spec = spec();
        for (String route : List.of("fifty-fifty", "ask-audience", "phone-a-friend", "ask-experts",
                "phone-a-friend/audio/{questionNumber}", "ask-experts/audio/{questionNumber}/{position}")) {
            boolean audio = route.contains("/audio/");
            var op = operation(spec, route, audio);
            assertThat(op.get("security").size()).isEqualTo(1);
            assertThat(op.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            assertThat(op.get("tags")).extracting(JsonNode::asString).containsExactly("Lifelines");
            assertThat(op.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2")).containsExactly("200");
            assertThat(op.get("responses").has("429")).isFalse();
            assertThat(op.get("responses").get("404").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("GAME_SESSION_NOT_FOUND");
            assertThat(op.get("description").asString()).contains("No refresh cookie or CSRF", "NOT YET DONE");
            if (audio) {
                assertThat(op.has("requestBody")).isFalse();
                assertThat(op.get("description").asString()).contains("separate GET", "Never forward", "Less than 2 whole seconds", "NOT YET VERIFIED");
                assertThat(op.get("responses").get("409").get("x-error-codes"))
                        .extracting(JsonNode::asString).contains("AUDIO_ASSET_STATE_CONFLICT", "AUDIO_PLAYBACK_EXPIRED").doesNotContain("GAME_ANSWER_EXPIRED", "GAME_LIFELINE_ALREADY_USED");
                assertThat(op.get("responses").get("503").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("AUDIO_STORAGE_UNAVAILABLE");
                for (var parameter : op.get("parameters")) if (!parameter.get("name").asString().equals("sessionId")) {
                    assertThat(parameter.get("schema").get("minimum").asInt()).isEqualTo(1);
                    assertThat(parameter.get("schema").get("maximum").asInt()).isEqualTo(parameter.get("name").asString().equals("position") ? 3 : 100);
                }
            } else {
                assertThat(op.get("requestBody").get("required").asBoolean()).isTrue();
                assertThat(op.get("description").asString()).contains("Authorize before replay", "exactly expiresAt", "original persisted outcome");
                assertThat(op.get("responses").get("409").get("x-error-codes")).extracting(JsonNode::asString)
                        .contains("REQUEST_ID_CONFLICT", "GAME_LIFELINE_ALREADY_USED", "GAME_ANSWER_EXPIRED");
                if (route.equals("ask-experts")) {
                    assertThat(op.get("responses").get("409").get("x-error-codes"))
                            .extracting(JsonNode::asString).contains("GAME_LIFELINE_LOCKED");
                    assertThat(op.get("description").asString()).contains("question 6", "question 5", "Legacy", "accepted receipts replay");
                } else {
                    assertThat(op.get("responses").get("409").get("x-error-codes"))
                            .extracting(JsonNode::asString).doesNotContain("GAME_LIFELINE_LOCKED");
                }
            }
            for (String code : op.get("responses").propertyNames()) assertThat(op.get("responses").get(code).get("headers").propertyNames())
                    .containsExactlyInAnyOrder("X-Request-ID", "Cache-Control");
        }
    }

    @Test void schemasDistinguishOriginalPollCurrentEmptyStateNullableAdviceAndExternalHeaderLists() throws Exception {
        var schemas = spec().get("components").get("schemas");
        var request = schemas.get("GameQuestionCommandRequest");
        assertThat(request.get("additionalProperties").asBoolean()).isFalse();
        assertThat(request.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("requestId", "questionNumber");
        var poll = schemas.get("AudienceResponse").get("properties").get("percentages");
        assertThat(poll.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("A", "B", "C", "D");
        assertThat(poll.get("additionalProperties").asBoolean()).isFalse();
        for (var percentage : poll.get("properties")) {
            assertThat(percentage.get("type").asString()).isEqualTo("integer");
            assertThat(percentage.get("minimum").asInt()).isZero();
            assertThat(percentage.get("maximum").asInt()).isEqualTo(100);
        }
        assertThat(schemas.get("AudienceStateResponse").get("properties").get("percentages").get("anyOf").get(1).get("maxProperties").asInt()).isZero();
        var fifty = schemas.get("FiftyFiftyResponse").get("properties").get("eliminatedOptions");
        assertThat(fifty.get("minItems").asInt()).isEqualTo(2);
        assertThat(fifty.get("maxItems").asInt()).isEqualTo(2);
        assertThat(fifty.get("uniqueItems").asBoolean()).isTrue();
        for (String name : List.of("PhoneFriendResponse", "ExpertPanelResponse")) {
            var expiry = schemas.get(name).get("properties").get("expiresAt");
            assertThat(expiry.get("anyOf").get(1).get("type").asString()).isEqualTo("null");
            assertThat(expiry.get("description").asString()).contains("Not an audio expiry", "later lifeline");
        }
        var experts = schemas.get("ExpertPanelResponse").get("properties").get("experts");
        assertThat(experts.get("minItems").asInt()).isEqualTo(3);
        assertThat(experts.get("maxItems").asInt()).isEqualTo(3);
        var signed = schemas.get("AudioPresignedRequestResponse");
        assertThat(signed.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("url", "headers", "expiresAt");
        var headers = signed.get("properties").get("headers").get("additionalProperties");
        assertThat(headers.get("type").asString()).isEqualTo("array");
        assertThat(headers.get("items").get("type").asString()).isEqualTo("string");
        assertThat(signed.get("properties").get("url").get("example").asString()).isEqualTo("https://audio.example.invalid/placeholder");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void realFourLifelinesKeepOriginalReplayCurrentProjectionTimingAndOwnedAudio(boolean timed) throws Exception {
        var spec = spec(); String auth = bearer(guest()); String session = active(auth, timed);
        var schemas = spec.get("components").get("schemas");
        var initial = data(read(auth, session, "/current-question"));
        shape(schemas.get("PhoneFriendStateResponse"), initial.get("phoneFriend"));
        shape(schemas.get("ExpertPanelStateResponse"), initial.get("expertPanel"));
        assertThat(initial.get("phoneFriend").get("used").asBoolean()).isFalse();
        var audiencePayload = intent(1);
        var audience = command(auth, session, "/lifelines/ask-audience", audiencePayload);
        matches(spec, "ask-audience", false, "AudienceResponse", audience);
        int total = 0; for (var share : data(audience).get("percentages")) total += share.asInt();
        assertThat(total).isEqualTo(100);
        var fifty = command(auth, session, "/lifelines/fifty-fifty", intent(1));
        matches(spec, "fifty-fifty", false, "FiftyFiftyResponse", fifty);
        assertThat(data(fifty).get("eliminatedOptions")).extracting(JsonNode::asString).hasSize(2).doesNotContain("A");
        var current = data(read(auth, session, "/current-question"));
        shape(schemas.get("AudienceStateResponse"), current.get("audience"));
        var projected = current.get("audience").get("percentages");
        assertThat(projected.get("A").asInt()).isGreaterThanOrEqualTo(51);
        total = 0; for (var share : projected) total += share.asInt(); assertThat(total).isEqualTo(100);
        for (var removed : data(fifty).get("eliminatedOptions")) assertThat(projected.get(removed.asString()).asInt()).isZero();
        assertThat(data(command(auth, session, "/lifelines/ask-audience", audiencePayload))).isEqualTo(data(audience));
        if (timed) assertThat(current.get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(30).toString());
        else assertThat(current.get("expiresAt").isNull()).isTrue();
        var phonePayload = intent(1);
        var phone = command(auth, session, "/lifelines/phone-a-friend", phonePayload);
        matches(spec, "phone-a-friend", false, "PhoneFriendResponse", phone);
        var panelPayload = intent(1);
        var panel = command(auth, session, "/lifelines/ask-experts", panelPayload);
        matches(spec, "ask-experts", false, "ExpertPanelResponse", panel);
        for (var member : data(panel).get("experts")) shape(schemas.get("ExpertSuggestionResponse"), member);
        if (timed) {
            assertThat(data(phone).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(60).toString());
            assertThat(data(panel).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(120).toString());
        } else {
            assertThat(data(phone).get("expiresAt").isNull()).isTrue();
            assertThat(data(panel).get("expiresAt").isNull()).isTrue();
        }
        assertThat(data(command(auth, session, "/lifelines/phone-a-friend", phonePayload))).isEqualTo(data(phone));
        assertThat(data(command(auth, session, "/lifelines/ask-experts", panelPayload))).isEqualTo(data(panel));
        current = data(read(auth, session, "/current-question"));
        assertThat(current.get("expiresAt")).isEqualTo(data(panel).get("expiresAt"));
        assertThat(current.get("phoneFriend").get("suggestion")).isEqualTo(data(phone));
        assertThat(current.get("expertPanel").get("panel")).isEqualTo(data(panel));
        var before = snapshot();
        for (String route : List.of("phone-a-friend", "ask-experts")) {
            String audioSuffix = route + "/audio/1" + (route.equals("ask-experts") ? "/2" : "");
            var played = read(auth, session, "/lifelines/" + audioSuffix);
            matches(spec, route + "/audio/{questionNumber}" + (route.equals("ask-experts") ? "/{position}" : ""), true, "AudioPresignedRequestResponse", played);
            assertThat(data(played).get("headers").get("X-Fixture")).extracting(JsonNode::asString).containsExactly("one", "two");
            assertThat(data(played).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(60).toString());
        }
        assertThat(snapshot()).isEqualTo(before);
        assertThat(command(auth, session, "/answers", Map.of("requestId", UUID.randomUUID(), "questionNumber", 1, "selectedOption", "A")).getResponse().getStatus()).isEqualTo(200);
        assertThat(command(auth, session, "/open-question", intent(2)).getResponse().getStatus()).isEqualTo(200);
        var next = data(read(auth, session, "/current-question"));
        for (String state : List.of("fiftyFifty", "audience", "phoneFriend", "expertPanel")) assertThat(next.get(state).get("used").asBoolean()).isTrue();
        assertThat(next.get("fiftyFifty").get("eliminatedOptions").isEmpty()).isTrue();
        assertThat(next.get("audience").get("percentages").isEmpty()).isTrue();
        assertThat(next.get("phoneFriend").get("suggestion").isNull()).isTrue();
        assertThat(next.get("expertPanel").get("panel").isNull()).isTrue();
    }

    @ParameterizedTest @ValueSource(strings = {"phone-a-friend", "ask-experts"})
    void missingApprovedContentReturnsDocumentedConflictWithoutConsumptionOrExtension(String route) throws Exception {
        var spec = spec(); String auth = bearer(guest()); String session = active(auth, true);
        for (UUID response : responses) jdbc.update("UPDATE advisor_responses SET status='DISABLED' WHERE id=?", response);
        var before = snapshot(); clearInvocations(audioStorage);
        var failed = command(auth, session, "/lifelines/" + route, intent(1));
        failure(spec, route, false, failed, 409, "GAME_LIFELINE_CONTENT_UNAVAILABLE");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void audioExpiryKeepsUntimedAdviceAndForeignAccessCannotReplayOrSign() throws Exception {
        var spec = spec(); String auth = bearer(guest()); String session = active(auth, false);
        var payload = intent(1);
        var phone = command(auth, session, "/lifelines/phone-a-friend", payload);
        matches(spec, "phone-a-friend", false, "PhoneFriendResponse", phone);
        String other = bearer(guest()); clearInvocations(audioStorage);
        failure(spec, "phone-a-friend", false, command(other, session, "/lifelines/phone-a-friend", payload), 404, "GAME_SESSION_NOT_FOUND");
        failure(spec, "phone-a-friend/audio/{questionNumber}", true, read(other, session, "/lifelines/phone-a-friend/audio/1"), 404, "GAME_SESSION_NOT_FOUND");
        audioNow = NOW.plusSeconds(60);
        var before = snapshot();
        failure(spec, "phone-a-friend/audio/{questionNumber}", true, read(auth, session, "/lifelines/phone-a-friend/audio/1"), 409, "AUDIO_PLAYBACK_EXPIRED");
        var current = data(read(auth, session, "/current-question"));
        assertThat(current.get("expiresAt").isNull()).isTrue();
        assertThat(current.get("phoneFriend").get("suggestion")).isEqualTo(data(phone));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void missingPublicationKeepsSavedTextAndReturnsDocumentedAudioConflict() throws Exception {
        var spec = spec(); String auth = bearer(guest()); String session = active(auth, true);
        var payload = intent(1); var panel = command(auth, session, "/lifelines/ask-experts", payload);
        matches(spec, "ask-experts", false, "ExpertPanelResponse", panel);
        UUID response = UUID.fromString(data(panel).get("experts").get(0).get("responseId").asString());
        jdbc.update("UPDATE audio_publications SET audio_asset_id=NULL WHERE id=?", response);
        var before = snapshot(); clearInvocations(audioStorage);
        failure(spec, "ask-experts/audio/{questionNumber}/{position}", true, read(auth, session, "/lifelines/ask-experts/audio/1/1"), 409, "AUDIO_ASSET_STATE_CONFLICT");
        assertThat(data(command(auth, session, "/lifelines/ask-experts", payload))).isEqualTo(data(panel));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    private void failure(JsonNode spec, String route, boolean audio, MvcResult actual, int status, String code) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(status);
        assertThat(body(actual).get("data").isNull()).isTrue();
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(operation(spec, route, audio).get("responses").get(Integer.toString(status)).get("x-error-codes"))
                .extracting(JsonNode::asString).contains(code);
    }

    @Test void documentationFetchDoesNotWriteCallStorageOrExposePersistedContentAndResolvesRefs() throws Exception {
        var mine = guest(); var before = snapshot(); clearInvocations(redis, audioStorage);
        var spec = spec();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis, audioStorage);
        assertThat(spec.toString()).doesNotContain("Private lifeline fixture", "Private approved fixture", "Private lifeline explanation",
                "fixture-only", PASSWORD, data(mine).get("accessToken").asString(), mine.getResponse().getCookie(cookies.refreshName()).getValue());
        checkRefs(spec, spec);
    }

    private void checkRefs(JsonNode root, JsonNode node) {
        if (node.isObject() && node.has("$ref")) {
            String ref = node.get("$ref").asString(); assertThat(ref).startsWith("#/");
            assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
        }
        if (node.isContainer()) for (var child : node) checkRefs(root, child);
    }
}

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
import jakarta.servlet.http.Cookie;
import com.whoisthegambleking.backend.support.AudioAdministrationSupport;
import com.whoisthegambleking.backend.support.AudioStorageFixtures;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import java.net.URI;
import java.util.Map;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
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

/** Real signed-JWT command/current contracts; synchronized contention remains F35.6. */
class ExpertPanelAccessIntegrationTest extends AudioAdministrationSupport {
    private static final String PATH = "/api/game-sessions";
    private static final UUID REQUEST = new UUID(0, 1);
    @Autowired private GameRuleVersionService versions;
    private final List<UUID> playerIds = new ArrayList<>();
    private final List<Long> questionIds = new ArrayList<>();
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private UUID ruleId;
    private final List<UUID> advisors = new ArrayList<>();
    private UUID reviewer;
    private UUID policy;
    private final List<UUID> responseIds = new ArrayList<>();
    private final List<UUID> assetIds = new ArrayList<>();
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F35_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F35_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F35_5_HTTP_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'A','B','C','D','A','Private explanation',?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : 4, category, subcategory, tier == 1 ? "Current question" : "Future question hidden",
                    "expert_http_" + tier, "a".repeat(64), timestamp);
        }
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var admin = new Account("expert-audio-review@example.test", "hash", AccountRole.ADMIN, NOW);
            entities.persist(admin); reviewer = admin.getId();
            var uploadPolicy = new AudioUploadPolicy(20971520, admin, NOW);
            entities.persist(uploadPolicy); policy = uploadPolicy.getId();
            for (int position = 1; position <= 3; position++) {
                var character = new Advisor("Expert " + position, NOW);
                entities.persist(character); advisors.add(character.getId());
                for (long questionId : questionIds) {
                    UUID version = jdbc.queryForObject("SELECT id FROM question_versions WHERE question_id=?", UUID.class, questionId);
                    for (String option : List.of("A", "B", "C", "D")) {
                        var response = new AdvisorResponse(character, entities.getReference(QuestionVersion.class, version),
                                AdvisorResponseRole.ASK_EXPERTS, option, "Approved suggestion " + option, NOW);
                        response.approve(admin, NOW); entities.persist(response); responseIds.add(response.getId());
                        var audio = new AudioAsset(response, uploadPolicy, 1024, 20971520, 1000, "a".repeat(64), admin, NOW);
                        audio.approve(admin, NOW); entities.persist(audio); assetIds.add(audio.getId());
                        entities.persist(new AudioAssetLocation(audio, AudioStorageFixtures.ENDPOINT, AudioStorageFixtures.BUCKET));
                        var publication = new AudioPublication(response, admin, NOW); publication.publish(audio, admin, NOW);
                        entities.persist(publication);
                    }
                }
            }
        });
        when(audioStorage.presignPlayback(any(), any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://audio.example.invalid/?signature=public-fixture"), Map.of(), call.getArgument(1)));
    }

    @AfterEach void removeOnlyOwnedGameAndCatalogFixtures() {
        for (UUID player : playerIds) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_expert_panel_uses WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_audience_uses WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE player_id=?", player);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_sessions WHERE player_id=?", player);
        }
        for (UUID response : responseIds) jdbc.update("DELETE FROM audio_publications WHERE id=?", response);
        for (UUID asset : assetIds) { jdbc.update("DELETE FROM audio_asset_locations WHERE id=?", asset); jdbc.update("DELETE FROM audio_assets WHERE id=?", asset); }
        for (UUID response : responseIds) jdbc.update("DELETE FROM advisor_responses WHERE id=?", response);
        if (policy != null) jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", policy);
        for (UUID advisor : advisors) jdbc.update("DELETE FROM advisors WHERE id=?", advisor);
        if (reviewer != null) jdbc.update("DELETE FROM accounts WHERE id=?", reviewer);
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
        return postCommand(actor, game, "lifelines/ask-experts", request, number);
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

    private MockHttpServletRequestBuilder audio(Actor actor, UUID game, int number) {
        return get(PATH + "/" + game + "/lifelines/ask-experts/audio/" + number + "/1")
                .header(HttpHeaders.AUTHORIZATION, actor.authorization());
    }

    private MockHttpServletRequestBuilder audio(Actor actor, UUID game, int number, int position) {
        return get(PATH + "/" + game + "/lifelines/ask-experts/audio/" + number + "/" + position)
                .header(HttpHeaders.AUTHORIZATION, actor.authorization());
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void ownerUsesReplaysReloadsAndPlaysOnlyExactSavedAudio(String role) throws Exception {
        var actor = actor(role); boolean timed = !role.equals("PLAYER"); UUID game = create(actor, timed);
        var initial = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(initial).get("expertPanel").get("used").asBoolean()).isFalse();
        assertThat(data(initial).get("expertPanel").get("panel").isNull()).isTrue();
        var old = openAndStart(actor, game);
        var used = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn(); success(used);
        assertThat(data(used).propertyNames()).containsExactlyInAnyOrder("sessionId", "questionNumber", "questionVersionId",
                "timerEnabled", "experts", "usedAt", "expiresAt");
        assertThat(data(used).get("experts").get(0).get("contentText").asString()).isEqualTo("Approved suggestion " + data(used).get("experts").get(0).get("suggestedOption").asString());
        if (timed) assertThat(data(used).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(90).toString());
        else assertThat(data(used).get("expiresAt").isNull()).isTrue();
        var before = snapshot();
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn(); success(reload);
        assertThat(data(reload).get("expertPanel").get("used").asBoolean()).isTrue();
        assertThat(data(reload).get("expertPanel").get("panel")).isEqualTo(data(used));
        assertThat(data(reload).get("expiresAt")).isEqualTo(data(used).get("expiresAt"));
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(used));
        assertThat(data(used).get("experts").size()).isEqualTo(3);
        for (int position = 0; position < 3; position++) {
            assertThat(data(used).get("experts").get(position).propertyNames())
                    .containsExactlyInAnyOrder("advisorId", "responseId", "suggestedOption", "contentText");
        }
        for (int position = 1; position <= 3; position++) {
            var playback = mvc.perform(audio(actor, game, 1, position)).andExpect(status().isOk()).andReturn(); success(playback);
            assertThat(data(playback).get("url").asString()).startsWith("https://audio.example.invalid/");
            assertThat(data(playback).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(60).toString());
            assertThat(data(playback).propertyNames()).containsExactlyInAnyOrder("url", "headers", "expiresAt");
        }
        var location = org.mockito.ArgumentCaptor.forClass(AudioAssetLocation.class);
        verify(audioStorage, org.mockito.Mockito.times(3)).presignPlayback(location.capture(), any());
        for (int position = 0; position < 3; position++) {
            assertThat(location.getAllValues().get(position).getAsset().getAdvisorResponse().getId().toString())
                    .isEqualTo(data(used).get("experts").get(position).get("responseId").asString());
        }
        assertThat(snapshot()).isEqualTo(before);
        assertThat(data(mvc.perform(postCommand(actor, game, "start-answering", START, 1)).andExpect(status().isOk()).andReturn()))
                .isEqualTo(data(old[1]));
        mvc.perform(answer(actor, game, new UUID(0, 5), 1, "A")).andExpect(status().isOk());
        mvc.perform(postCommand(actor, game, "open-question", new UUID(0, 6), 2)).andExpect(status().isOk());
        var next = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(next).get("expertPanel").get("used").asBoolean()).isTrue();
        assertThat(data(next).get("expertPanel").get("panel").isNull()).isTrue();
        failure(mvc.perform(audio(actor, game, 1)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(used));
    }

    @Test void unusedAndForeignGameCannotGrantAudioOrReadAdvice() throws Exception {
        var owner = actor("GUEST"); var other = actor("PLAYER"); UUID game = create(owner, true); openAndStart(owner, game);
        var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(audio(owner, game, 1)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        mvc.perform(help(owner, game, HELP, 1)).andExpect(status().isOk()); before = snapshot();
        failure(mvc.perform(help(other, game, HELP, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        failure(mvc.perform(audio(other, game, 1)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        failure(mvc.perform(current(other, game)).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked"})
    void persistedIdentityChangesDenyReplayReloadAndAudio(String state) throws Exception {
        var actor = actor("PLAYER"); UUID game = create(actor, false); openAndStart(actor, game);
        mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk());
        if (state.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        int statusCode = state.equals("revoked") ? 401 : 403;
        String code = state.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN";
        var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().is(statusCode)).andReturn(), code);
        failure(mvc.perform(audio(actor, game, 1)).andExpect(status().is(statusCode)).andReturn(), code);
        failure(mvc.perform(current(actor, game)).andExpect(status().is(statusCode)).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings = {"text", "advisor", "audio", "publication", "location"})
    void ineligibleCurrentAudioDoesNotSuppressOriginalTextOrUseHistoricalFallback(String changed) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, false); openAndStart(actor, game);
        var used = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        UUID response = UUID.fromString(data(used).get("experts").get(0).get("responseId").asString());
        UUID asset = jdbc.queryForObject("SELECT audio_asset_id FROM audio_publications WHERE id=?", UUID.class, response);
        switch (changed) {
            case "text" -> jdbc.update("UPDATE advisor_responses SET status='DISABLED' WHERE id=?", response);
            case "advisor" -> jdbc.update("UPDATE advisors SET enabled=FALSE WHERE id=?", UUID.fromString(data(used).get("experts").get(0).get("advisorId").asString()));
            case "audio" -> jdbc.update("UPDATE audio_assets SET status='DISABLED' WHERE id=?", asset);
            case "publication" -> jdbc.update("UPDATE audio_publications SET audio_asset_id=NULL WHERE id=?", response);
            default -> jdbc.update("DELETE FROM audio_asset_locations WHERE id=?", asset);
        }
        var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(audio(actor, game, 1)).andExpect(status().isConflict()).andReturn(), "AUDIO_ASSET_STATE_CONFLICT");
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(reload).get("expertPanel").get("panel")).isEqualTo(data(used));
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(used));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void missingSecondMembersAudioLeavesOtherPositionsAndOriginalPanelAvailable() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, false); openAndStart(actor, game);
        var used = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        UUID response = UUID.fromString(data(used).get("experts").get(1).get("responseId").asString());
        jdbc.update("UPDATE audio_publications SET audio_asset_id=NULL WHERE id=?", response);
        var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(audio(actor, game, 1, 2)).andExpect(status().isConflict()).andReturn(), "AUDIO_ASSET_STATE_CONFLICT");
        verifyNoInteractions(audioStorage);
        mvc.perform(audio(actor, game, 1, 1)).andExpect(status().isOk());
        mvc.perform(audio(actor, game, 1, 3)).andExpect(status().isOk());
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(reload).get("expertPanel").get("panel")).isEqualTo(data(used));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void invalidPositionCannotReadContentOrSignAnArbitraryAsset() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk());
        var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(audio(actor, game, 1, 0)).andExpect(status().isBadRequest()).andReturn(), "INVALID_REQUEST");
        failure(mvc.perform(audio(actor, game, 1, 4)).andExpect(status().isBadRequest()).andReturn(), "INVALID_REQUEST");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void newUseWithNoApprovedMatchingTextCannotConsumeOrExtend() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        jdbc.update("UPDATE advisor_responses SET status='DISABLED' WHERE advisor_id=?", advisors.getFirst());
        var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isConflict()).andReturn(), "GAME_LIFELINE_CONTENT_UNAVAILABLE");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "duplicate", "coercion", "trailing"})
    void expertCommandUsesStrictSharedJsonContract(String bad) throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        String body = switch (bad) {
            case "unknown" -> command(HELP, 1).replace("}", ",\"timerEnabled\":false}");
            case "duplicate" -> command(HELP, 1).replace("}", ",\"questionNumber\":1}");
            case "coercion" -> "{\"requestId\":\"" + HELP + "\",\"questionNumber\":\"1\"}";
            default -> command(HELP, 1) + " {}";
        };
        var before = snapshot();
        failure(mvc.perform(post(PATH + "/" + game + "/lifelines/ask-experts").header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest()).andReturn(), "INVALID_REQUEST");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anonymousAndCookieOnlyRequestsCannotUseExpertOrMintAudio() throws Exception {
        String path = PATH + "/" + new UUID(0, 999) + "/lifelines/ask-experts";
        var before = snapshot(); clearInvocations(audioStorage);
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(command(HELP, 1))).andExpect(status().isUnauthorized());
        mvc.perform(get(path + "/audio/1/1").cookie(new jakarta.servlet.http.Cookie("access_token", "fixture"))).andExpect(status().isUnauthorized());
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void playbackReissueCannotMoveFixedWindowAndUntimedExpiryCreatesNoDeadline() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, false); openAndStart(actor, game);
        var used = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        audioNow = NOW.plusSeconds(30);
        var played = mvc.perform(audio(actor, game, 1, 2)).andExpect(status().isOk()).andReturn();
        assertThat(data(played).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(60).toString());
        audioNow = NOW.plusSeconds(60); var before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(audio(actor, game, 1, 3)).andExpect(status().isConflict()).andReturn(), "AUDIO_PLAYBACK_EXPIRED");
        var reload = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn();
        assertThat(data(reload).get("expiresAt").isNull()).isTrue();
        assertThat(data(reload).get("expertPanel").get("panel")).isEqualTo(data(used));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void timedReloadPreservesExtendedWindowAndReconcilesAtItsExactDeadline() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        var used = mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn();
        audioNow = NOW.plusSeconds(35);
        var before = snapshot();
        var active = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn(); success(active);
        assertThat(data(active).get("phase").asString()).isEqualTo("QUESTION_ACTIVE");
        assertThat(data(active).get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(90).toString());
        assertThat(data(active).get("expertPanel").get("panel")).isEqualTo(data(used));
        assertThat(snapshot()).isEqualTo(before);
        audioNow = NOW.plusSeconds(90);
        var finished = mvc.perform(current(actor, game)).andExpect(status().isOk()).andReturn(); success(finished);
        assertThat(data(finished).get("phase").asString()).isEqualTo("FINISHED");
        assertThat(data(finished).get("expertPanel").get("used").asBoolean()).isTrue();
        assertThat(data(finished).get("expertPanel").get("panel")).isEqualTo(data(used));
        assertThat(jdbc.queryForObject("SELECT outcome FROM game_answers WHERE session_id=?", String.class, game)).isEqualTo("TIMEOUT");
        before = snapshot(); clearInvocations(audioStorage);
        failure(mvc.perform(audio(actor, game, 1, 3)).andExpect(status().isConflict()).andReturn(), "GAME_SESSION_STATE_CONFLICT");
        assertThat(data(mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()).andReturn())).isEqualTo(data(used));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void requestReuseWithAnotherPayloadOrActionConflictsWithoutChangingState() throws Exception {
        var actor = actor("GUEST"); UUID game = create(actor, true); openAndStart(actor, game);
        mvc.perform(help(actor, game, HELP, 1)).andExpect(status().isOk()); var before = snapshot();
        failure(mvc.perform(help(actor, game, HELP, 2)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(help(actor, game, START, 1)).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        failure(mvc.perform(help(actor, game, new UUID(0, 12), 1)).andExpect(status().isConflict()).andReturn(), "GAME_LIFELINE_ALREADY_USED");
        assertThat(snapshot()).isEqualTo(before);
    }
}

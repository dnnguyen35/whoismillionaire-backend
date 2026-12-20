package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.ExpertPanelResponse;
import com.whoisthegambleking.backend.dto.response.ExpertSuggestionResponse;
import java.util.ArrayList;
import org.junit.jupiter.params.provider.CsvSource;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudioUploadTicketMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioPublicationRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AudioStorageFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ExpertPanelAudioServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:00:00Z");
    private final ExpertPanelService experts = mock(ExpertPanelService.class);
    private final AdvisorRepository advisors = mock(AdvisorRepository.class);
    private final AdvisorResponseRepository responses = mock(AdvisorResponseRepository.class);
    private final AudioPublicationRepository publications = mock(AudioPublicationRepository.class);
    private final AudioAssetRepository assets = mock(AudioAssetRepository.class);
    private final AudioAssetLocationRepository locations = mock(AudioAssetLocationRepository.class);
    @SuppressWarnings("unchecked") private final ObjectProvider<R2AudioStorage> provider = mock(ObjectProvider.class);
    private final R2AudioStorage storage = mock(R2AudioStorage.class);
    private final Player player = new Player("Guest", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(300));
    private final PlayerPrincipal actor = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final UUID version = new UUID(0, 1);
    private final Account admin = new Account("audio@example.test", "hash", AccountRole.ADMIN, NOW);
    private final Advisor advisor = new Advisor("Advisor", NOW);
    private GameSession game;
    private ExpertPanelResponse saved;
    private AdvisorResponse response;
    private AudioAsset asset;
    private AudioAssetLocation location;
    private final List<AdvisorResponse> panel = new ArrayList<>();
    private final Map<UUID, AudioAsset> recordings = new java.util.HashMap<>();

    @BeforeEach void ready() {
        var question = mock(QuestionVersion.class); when(question.getId()).thenReturn(version);
        response = new AdvisorResponse(advisor, question, AdvisorResponseRole.ASK_EXPERTS, "A", "Saved advice", NOW);
        response.approve(admin, NOW);
        var policy = new AudioUploadPolicy(20971520, admin, NOW);
        asset = new AudioAsset(response, policy, 1024, 20971520, 1000, "a".repeat(64), admin, NOW);
        asset.approve(admin, NOW);
        var publication = new AudioPublication(response, admin, NOW); publication.publish(asset, admin, NOW);
        location = new AudioAssetLocation(asset, AudioStorageFixtures.ENDPOINT, AudioStorageFixtures.BUCKET);
        var rule = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false)), 10, 120, true, true, true), NOW);
        game = new GameSession(player, rule, true, new UUID(0, 2),
                List.of(new QuestionSelectionCandidate(1, version, 1, 1, 1, "fixture")), NOW);
        game.present(1, NOW, NOW.plusSeconds(10)); game.startAnswering(NOW, NOW.plusSeconds(30));
        panel.add(response);
        for (int position = 2; position <= 3; position++) {
            var character = new Advisor("Expert " + position, NOW);
            var content = new AdvisorResponse(character, question, AdvisorResponseRole.ASK_EXPERTS, "A", "Saved advice", NOW);
            content.approve(admin, NOW); panel.add(content);
            var recording = new AudioAsset(content, policy, 1024, 20971520, 1000, "a".repeat(64), admin, NOW);
            recording.approve(admin, NOW); recordings.put(content.getId(), recording);
            var selected = new AudioPublication(content, admin, NOW); selected.publish(recording, admin, NOW);
            var stored = new AudioAssetLocation(recording, AudioStorageFixtures.ENDPOINT, AudioStorageFixtures.BUCKET);
            when(advisors.lockCurrent(character.getId())).thenReturn(Optional.of(character));
            when(responses.lockCurrent(content.getId())).thenReturn(Optional.of(content));
            when(publications.lockCurrent(content.getId())).thenReturn(Optional.of(selected));
            when(assets.lockCurrent(recording.getId())).thenReturn(Optional.of(recording));
            when(locations.findById(recording.getId())).thenReturn(Optional.of(stored));
        }
        saved = new ExpertPanelResponse(game.getId(), 1, version, true, panel.stream().map(r ->
                new ExpertSuggestionResponse(r.getAdvisor().getId(), r.getId(), "A", "Saved advice")).toList(), NOW, NOW.plusSeconds(30));
        when(experts.lockOwned(actor, game.getId())).thenAnswer(call -> new ExpertPanelService.OwnedGame(game, family, NOW));
        when(experts.currentLocked(game, NOW)).thenAnswer(call -> saved);
        when(advisors.lockCurrent(advisor.getId())).thenReturn(Optional.of(advisor));
        when(responses.lockCurrent(response.getId())).thenReturn(Optional.of(response));
        when(publications.lockCurrent(response.getId())).thenReturn(Optional.of(publication));
        when(assets.lockCurrent(asset.getId())).thenReturn(Optional.of(asset));
        recordings.put(response.getId(), asset);
        when(publications.findEligibleAsset(any(), any(), any(), any()))
                .thenAnswer(call -> Optional.ofNullable(recordings.get(call.getArgument(0))));
        when(locations.findById(asset.getId())).thenReturn(Optional.of(location));
        when(provider.getIfAvailable()).thenReturn(storage);
        when(storage.presignPlayback(any(), any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://audio.example.invalid/?signature=fixture"), Map.of(), call.getArgument(1)));
    }

    private ExpertPanelAudioService service(Clock clock) {
        return new ExpertPanelAudioService(experts, advisors, responses, publications, assets, locations, provider,
                Mappers.getMapper(AudioUploadTicketMapper.class), AudioStorageFixtures.properties(), clock);
    }
    private ExpertPanelAudioService service(long seconds) { return service(Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC)); }
    private void error(Runnable work, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, work::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    @ParameterizedTest @CsvSource({"true,1", "false,2", "true,3"})
    void urlIsBoundToExactOutcomeAndFixedWindowWithoutChangingDeadline(boolean timed, int position) {
        if (!timed) { ReflectionTestUtils.setField(game, "timerEnabled", false); ReflectionTestUtils.setField(game, "expiresAt", null); }
        var result = service(5).playback(actor, game.getId(), 1, position);
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(timed ? 30 : 60));
        assertThat(result.url().getHost()).isEqualTo("audio.example.invalid");
        assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(result.toString()).doesNotContain("signature=fixture");
        assertThat(service(6).playback(actor, game.getId(), 1, position).expiresAt()).isEqualTo(result.expiresAt());
        var binding = org.mockito.ArgumentCaptor.forClass(AudioAssetLocation.class);
        verify(storage, org.mockito.Mockito.times(2)).presignPlayback(binding.capture(), any());
        assertThat(binding.getAllValues()).allSatisfy(value ->
                assertThat(value.getAsset().getAdvisorResponse().getId()).isEqualTo(panel.get(position - 1).getId()));
    }

    @Test void familyExpiryShortensTheCapabilityWindow() {
        ReflectionTestUtils.setField(family, "expiresAt", NOW.plusSeconds(12));
        assertThat(service(5).playback(actor, game.getId(), 1, 1).expiresAt()).isEqualTo(NOW.plusSeconds(12));
    }

    @ParameterizedTest @ValueSource(strings = {"unused", "otherQuestion", "finished"})
    void noAudioCanBeReadBeforeUseOrAfterQuestionEnds(String invalid) {
        if (invalid.equals("unused")) saved = null;
        if (invalid.equals("finished")) game.finishAbandoned(NOW.plusSeconds(1));
        error(() -> service(5).playback(actor, game.getId(), invalid.equals("otherQuestion") ? 2 : 1, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        verifyNoInteractions(advisors, responses, publications, storage);
    }

    @ParameterizedTest @ValueSource(strings = {"advisor", "response", "publication", "asset", "eligible", "location"})
    void missingOrIneligibleExactAudioNeverFallsBack(String missing) {
        switch (missing) {
            case "advisor" -> when(advisors.lockCurrent(any())).thenReturn(Optional.empty());
            case "response" -> when(responses.lockCurrent(any())).thenReturn(Optional.empty());
            case "publication" -> when(publications.lockCurrent(any())).thenReturn(Optional.empty());
            case "asset" -> when(assets.lockCurrent(any())).thenReturn(Optional.empty());
            case "eligible" -> when(publications.findEligibleAsset(any(), any(), any(), any())).thenReturn(Optional.empty());
            default -> when(locations.findById(any())).thenReturn(Optional.empty());
        }
        error(() -> service(5).playback(actor, game.getId(), 1, 1), ErrorCode.AUDIO_ASSET_STATE_CONFLICT);
        verifyNoInteractions(storage);
    }

    @Test void clearedPublicationCannotUseHistoricallyApprovedAudio() {
        when(publications.lockCurrent(response.getId())).thenReturn(Optional.of(new AudioPublication(response, admin, NOW)));
        error(() -> service(5).playback(actor, game.getId(), 1, 1), ErrorCode.AUDIO_ASSET_STATE_CONFLICT);
        verifyNoInteractions(storage);
    }

    @Test void missingStorageFailsWithoutChangingGameOrText() {
        when(provider.getIfAvailable()).thenReturn(null);
        error(() -> service(5).playback(actor, game.getId(), 1, 1), ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        assertThat(saved.experts().getFirst().contentText()).isEqualTo("Saved advice");
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(30));
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "family", "backward"})
    void clockAndFamilyAreRecheckedAfterAudioLocks(String boundary) {
        var clock = mock(Clock.class);
        if (boundary.equals("backward")) {
            var owned = new ExpertPanelService.OwnedGame(game, family, NOW.plusSeconds(5));
            when(experts.lockOwned(actor, game.getId())).thenReturn(owned);
            when(experts.currentLocked(game, NOW.plusSeconds(5))).thenReturn(saved);
        }
        when(clock.instant()).thenReturn(boundary.equals("family") ? family.getExpiresAt()
                : boundary.equals("backward") ? NOW.plusSeconds(4) : NOW.plusSeconds(30));
        error(() -> service(clock).playback(actor, game.getId(), 1, 1), boundary.equals("family") ? ErrorCode.UNAUTHENTICATED
                : boundary.equals("backward") ? ErrorCode.INTERNAL_ERROR : ErrorCode.AUDIO_PLAYBACK_EXPIRED);
        verifyNoInteractions(storage);
    }

    @ParameterizedTest @ValueSource(strings = {"tooLong", "alreadyExpired", "expiredDuringSigning"})
    void invalidSignerExpiryOrLateSigningDoesNotLeakCapability(String bad) {
        when(storage.presignPlayback(any(), any())).thenReturn(new R2AudioStorage.SignedRequest(
                URI.create("https://audio.example.invalid/?signature=fixture"), Map.of(), NOW.plusSeconds(bad.equals("tooLong") ? 31 : 4)));
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW.plusSeconds(5), NOW.plusSeconds(bad.equals("expiredDuringSigning") ? 30 : 5));
        error(() -> service(clock).playback(actor, game.getId(), 1, 1), ErrorCode.AUDIO_PLAYBACK_EXPIRED);
    }

    @Test void invalidQuestionInputDoesNotReadIdentityOrStorage() {
        error(() -> service(5).playback(actor, game.getId(), 101, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(5).playback(actor, game.getId(), 1, 0), ErrorCode.INVALID_REQUEST);
        error(() -> service(5).playback(actor, game.getId(), 1, 4), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(experts, storage);
    }
    @Test void clockCannotMoveBackwardDuringSigning() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW.plusSeconds(5), NOW.plusSeconds(4));
        error(() -> service(clock).playback(actor, game.getId(), 1, 1), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(30));
    }

    @Test void mismatchedSuggestedOptionCannotMintAudioEvenIfEligibilityQueryIsWrong() {
        ReflectionTestUtils.setField(response, "suggestedOption", "B");
        error(() -> service(5).playback(actor, game.getId(), 1, 1), ErrorCode.AUDIO_ASSET_STATE_CONFLICT);
        verifyNoInteractions(storage);
    }

}

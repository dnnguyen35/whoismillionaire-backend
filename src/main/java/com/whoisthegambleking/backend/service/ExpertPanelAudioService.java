package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioPresignedRequestResponse;
import com.whoisthegambleking.backend.dto.response.ExpertPanelResponse;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudioUploadTicketMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioPublicationRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Short-lived read capability for the owned persisted expert panel. Does not mutate gameplay. */
@Service
public class ExpertPanelAudioService {
    private final ExpertPanelService experts;
    private final AdvisorRepository advisors;
    private final AdvisorResponseRepository responses;
    private final AudioPublicationRepository publications;
    private final AudioAssetRepository assets;
    private final AudioAssetLocationRepository locations;
    private final ObjectProvider<R2AudioStorage> storage;
    private final AudioUploadTicketMapper mapper;
    private final AudioStorageProperties properties;
    private final Clock clock;

    public ExpertPanelAudioService(ExpertPanelService experts, AdvisorRepository advisors,
            AdvisorResponseRepository responses, AudioPublicationRepository publications, AudioAssetRepository assets,
            AudioAssetLocationRepository locations, ObjectProvider<R2AudioStorage> storage,
            AudioUploadTicketMapper mapper, AudioStorageProperties properties, Clock clock) {
        this.experts = experts;
        this.advisors = advisors;
        this.responses = responses;
        this.publications = publications;
        this.assets = assets;
        this.locations = locations;
        this.storage = storage;
        this.mapper = mapper;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public AudioPresignedRequestResponse playback(PlayerPrincipal principal, UUID sessionId, int number, int position) {
        if (number < 1 || number > 100 || position < 1 || position > 3) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = experts.lockOwned(principal, sessionId);
        var saved = experts.currentLocked(owned.game(), owned.now());
        if (saved == null || saved.questionNumber() != number
                || !Integer.valueOf(number).equals(owned.game().getCurrentQuestionNumber())
                || owned.game().getPhase() != GameSessionPhase.QUESTION_ACTIVE
                || owned.game().getActivePlayerId() == null) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        windowEnd(owned, saved, owned.now());
        var member = saved.experts().get(position - 1);
        var advisor = advisors.lockCurrent(member.advisorId()).orElseThrow(this::ineligible);
        var response = responses.lockCurrent(member.responseId()).orElseThrow(this::ineligible);
        var publication = publications.lockCurrent(member.responseId()).orElseThrow(this::ineligible);
        if (publication.getAsset() == null) throw ineligible();
        var asset = assets.lockCurrent(publication.getAsset().getId()).orElseThrow(this::ineligible);
        var now = clock.instant();
        var end = windowEnd(owned, saved, now);
        if (!response.getAdvisor().getId().equals(advisor.getId())
                || !response.getQuestionVersion().getId().equals(saved.questionVersionId())
                || response.getRole() != AdvisorResponseRole.ASK_EXPERTS
                || !response.getSuggestedOption().equals(member.suggestedOption())
                || !asset.getAdvisorResponse().getId().equals(member.responseId())
                || now.isBefore(response.getUpdatedAt()) || now.isBefore(asset.getUpdatedAt())) {
            throw ineligible();
        }
        var eligible = publications.findEligibleAsset(member.responseId(), properties.endpoint(), properties.bucket(), now)
                .orElseThrow(this::ineligible);
        if (!eligible.getId().equals(asset.getId())) throw ineligible();
        var location = locations.findById(asset.getId()).orElseThrow(this::ineligible);
        var adapter = storage.getIfAvailable();
        if (adapter == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        // Static-credential signing performs no remote I/O while these SQL locks are held.
        var signed = adapter.presignPlayback(location, end);
        var after = clock.instant();
        if (after.isBefore(now)) throw new AppException(ErrorCode.INTERNAL_ERROR);
        windowEnd(owned, saved, after);
        if (signed.expiresAt().isAfter(end) || !after.isBefore(signed.expiresAt())) {
            throw new AppException(ErrorCode.AUDIO_PLAYBACK_EXPIRED);
        }
        return mapper.toResponse(signed);
    }

    private Instant windowEnd(ExpertPanelService.OwnedGame owned, ExpertPanelResponse saved, Instant now) {
        if (!owned.family().isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (now.isBefore(owned.now()) || now.isBefore(saved.usedAt())) throw new AppException(ErrorCode.INTERNAL_ERROR);
        var end = saved.usedAt().plus(properties.previewUrlTtl());
        if (owned.family().getExpiresAt().isBefore(end)) end = owned.family().getExpiresAt();
        if (owned.game().isTimerEnabled() && owned.game().getExpiresAt().isBefore(end)) end = owned.game().getExpiresAt();
        if (Duration.between(now, end).getSeconds() < 2) throw new AppException(ErrorCode.AUDIO_PLAYBACK_EXPIRED);
        return end;
    }

    private AppException ineligible() { return new AppException(ErrorCode.AUDIO_ASSET_STATE_CONFLICT); }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioPublicationResponse;
import com.whoisthegambleking.backend.dto.response.AudioAssetResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.dto.response.AudioReviewResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AudioAssetMapper;
import com.whoisthegambleking.backend.mapper.AudioPublicationMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioPublicationRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
public class AudioReviewService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AdvisorRepository advisors;
    private final AdvisorResponseRepository responses;
    private final AudioAssetRepository assets;
    private final AudioAssetLocationRepository locations;
    private final AudioPublicationRepository publications;
    private final AdminAuditLogRepository audits;
    private final AudioAssetMapper assetMapper;
    private final AudioPublicationMapper mapper;
    private final AudioStorageProperties properties;
    private final Clock clock;

    public AudioReviewService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AdvisorRepository advisors, AdvisorResponseRepository responses, AudioAssetRepository assets,
            AudioAssetLocationRepository locations, AudioPublicationRepository publications, AdminAuditLogRepository audits,
            AudioAssetMapper assetMapper, AudioPublicationMapper mapper, AudioStorageProperties properties, Clock clock) {
        this.identities=identities; this.sessions=sessions; this.advisors=advisors; this.responses=responses;
        this.assets=assets; this.locations=locations; this.publications=publications; this.audits=audits;
        this.assetMapper=assetMapper; this.mapper=mapper; this.properties=properties; this.clock=clock;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioReviewResponse approve(PlayerPrincipal principal, UUID assetId, Long expectedRevision, Long expectedPublicationRevision) {
        var context=lockForReview(principal,assetId,expectedRevision,expectedPublicationRevision);
        var asset=context.asset(); var publication=context.publication();
        if (context.response().getStatus()!=AdvisorResponseStatus.APPROVED) throw new AppException(ErrorCode.AUDIO_APPROVAL_REQUIRES_CONTENT);
        if (asset.getStatus()==AudioAssetStatus.DISABLED) throw new AppException(ErrorCode.AUDIO_REVIEW_STATE_CONFLICT);
        var location=locations.findById(assetId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_LOCATION_UNAVAILABLE));
        if (!Objects.equals(location.getEndpoint(),properties.endpoint()) || !Objects.equals(location.getBucket(),properties.bucket())) {
            throw new AppException(ErrorCode.AUDIO_LOCATION_UNAVAILABLE);
        }
        var now=clock.instant(); requireTime(context,publication,now);
        if (publication==null) {
            publication=publications.saveAndFlush(new AudioPublication(context.response(),context.admin().account(),now));
            now=clock.instant(); requireTime(context,publication,now);
        }
        if (asset.getStatus()==AudioAssetStatus.DRAFT) {
            asset.approve(context.admin().account(),now);
            audit(principal,asset,"AUDIO_APPROVED","Approved audio asset",now);
        }
        if (publication.getAsset()==null || !publication.getAsset().getId().equals(assetId)) {
            publication.publish(asset,context.admin().account(),now);
            audit(principal,asset,"AUDIO_PUBLISHED","Selected current audio asset",now);
        }
        publications.flush();
        now=clock.instant(); requireTime(context,publication,now);
        return result(asset,publication,now);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioReviewResponse disable(PlayerPrincipal principal, UUID assetId, Long expectedRevision, Long expectedPublicationRevision) {
        var context=lockForReview(principal,assetId,expectedRevision,expectedPublicationRevision);
        var asset=context.asset(); var publication=context.publication(); var now=clock.instant();
        requireTime(context,publication,now);
        if (asset.getStatus()!=AudioAssetStatus.DISABLED) {
            asset.disable(now); audit(principal,asset,"AUDIO_DISABLED","Disabled audio asset",now);
        }
        if (publication!=null && publication.getAsset()!=null && publication.getAsset().getId().equals(assetId)) {
            publication.clear(context.admin().account(),now);
            audit(principal,asset,"AUDIO_UNPUBLISHED","Cleared current audio selection",now);
        }
        publications.flush(); now=clock.instant(); requireTime(context,publication,now);
        return result(asset,publication,now);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioPublicationResponse current(PlayerPrincipal principal, UUID responseId) {
        var admin=requireCurrentAdmin(principal);
        if (responseId==null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var response=lockResponse(responseId);
        var publication=publications.lockCurrent(responseId).orElse(null);
        var now=clock.instant(); requireActive(admin.family(),now);
        return publicationResponse(publication,response.getId(),now);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<AudioAssetResponse> queue(PlayerPrincipal principal, AudioAssetStatus status, UUID responseId, int page, int size) {
        var admin=requireCurrentAdmin(principal);
        if (status==null || page<0 || page>10000 || size<1 || size>100) throw new AppException(ErrorCode.INVALID_FILTER);
        if (responseId!=null) responses.findById(responseId).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND));
        var result=assets.findReviewPage(status,responseId,page,size).map(assetMapper::toResponse);
        requireActive(admin.family(),clock.instant());
        return PageResponse.from(result);
    }

    private ReviewContext lockForReview(PlayerPrincipal principal, UUID id, Long expectedRevision, Long expectedPublicationRevision) {
        var admin=requireCurrentAdmin(principal);
        if (id==null || expectedRevision==null || expectedRevision<0 || expectedPublicationRevision==null || expectedPublicationRevision<0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var candidate=assets.findById(id).orElseThrow(() -> new AppException(ErrorCode.AUDIO_ASSET_NOT_FOUND));
        var response=lockResponse(candidate.getAdvisorResponse().getId());
        var publication=publications.lockCurrent(response.getId()).orElse(null);
        var asset=assets.lockCurrent(id).orElseThrow(() -> new AppException(ErrorCode.AUDIO_ASSET_NOT_FOUND));
        var context=new ReviewContext(admin,response,asset,publication);
        requireTime(context,publication,clock.instant());
        if (asset.getRevision()!=expectedRevision || (publication==null ? 0 : publication.getRevision())!=expectedPublicationRevision) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        return context;
    }

    private AdvisorResponse lockResponse(UUID id) {
        var candidate=responses.findById(id).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND));
        advisors.lockCurrent(candidate.getAdvisor().getId()).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_NOT_FOUND));
        return responses.lockCurrent(id).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND));
    }

    private void requireTime(ReviewContext context, AudioPublication publication, Instant now) {
        requireActive(context.admin().family(),now);
        if (now.isBefore(context.asset().getUpdatedAt()) || now.isBefore(context.response().getUpdatedAt())
                || (publication!=null && now.isBefore(publication.getUpdatedAt()))) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
    }

    private AudioReviewResponse result(AudioAsset asset, AudioPublication publication, Instant now) {
        return mapper.toReview(assetMapper.toResponse(asset),publicationResponse(publication,asset.getAdvisorResponse().getId(),now));
    }

    private AudioPublicationResponse publicationResponse(AudioPublication publication, UUID responseId, Instant now) {
        boolean eligible=publication!=null && publication.getAsset()!=null
                && publications.findEligibleAsset(responseId,properties.endpoint(),properties.bucket(),now).isPresent();
        return mapper.toPublication(publication,responseId,eligible);
    }

    private void audit(PlayerPrincipal principal, AudioAsset asset, String action, String summary, Instant now) {
        audits.save(new AdminAuditLog(principal.playerId().toString(),action,asset.getId().toString(),summary,now));
    }

    private AdminContext requireCurrentAdmin(PlayerPrincipal principal) {
        if (principal == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || principal.playerId() == null || principal.accountId() == null || principal.authSessionId() == null) throw denied();
        var player = identities.lockCurrentPlayer(principal.playerId()).orElseThrow(this::denied);
        if (player.getAccount() == null || !player.getAccount().getId().equals(principal.accountId())) throw denied();
        var account = identities.lockCurrentAccount(principal.accountId()).orElseThrow(this::denied);
        if (account.getRole() != AccountRole.ADMIN || account.getStatus() != AccountStatus.ACTIVE) throw denied();
        if (!sessions.findFamilyIds(player.getId()).contains(principal.authSessionId())) throw denied();
        var family = sessions.lockCurrentFamily(principal.authSessionId(), player.getId()).orElseThrow(this::denied);
        requireActive(family, clock.instant());
        return new AdminContext(account, family);
    }

    private void requireActive(AuthSession family, Instant now) {
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(now)) throw denied();
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
    private record AdminContext(Account account, AuthSession family) {}
    private record ReviewContext(AdminContext admin, AdvisorResponse response, AudioAsset asset, AudioPublication publication) {}
}

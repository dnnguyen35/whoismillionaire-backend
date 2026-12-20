package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioAssetResponse;
import com.whoisthegambleking.backend.dto.response.AudioPresignedRequestResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudioAssetMapper;
import com.whoisthegambleking.backend.mapper.AudioUploadTicketMapper;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
public class AudioAdministrationService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AdvisorResponseRepository responses;
    private final AudioAssetRepository assets;
    private final AudioAssetLocationRepository locations;
    private final AudioAssetMapper mapper;
    private final AudioUploadTicketMapper signingMapper;
    private final ObjectProvider<R2AudioStorage> storage;
    private final AudioStorageProperties properties;
    private final Clock clock;

    public AudioAdministrationService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AdvisorResponseRepository responses, AudioAssetRepository assets, AudioAssetLocationRepository locations,
            AudioAssetMapper mapper, AudioUploadTicketMapper signingMapper, ObjectProvider<R2AudioStorage> storage,
            AudioStorageProperties properties, Clock clock) {
        this.identities = identities; this.sessions = sessions; this.responses = responses;
        this.assets = assets; this.locations = locations; this.mapper = mapper;
        this.signingMapper = signingMapper; this.storage = storage; this.properties = properties; this.clock = clock;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioAssetResponse get(PlayerPrincipal principal, UUID assetId) {
        var family = requireCurrentAdmin(principal);
        if (assetId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var asset = assets.findById(assetId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_ASSET_NOT_FOUND));
        requireActive(family, clock.instant());
        return mapper.toResponse(asset);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<AudioAssetResponse> list(PlayerPrincipal principal, UUID responseId, int page, int size) {
        var family = requireCurrentAdmin(principal);
        if (responseId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new AppException(ErrorCode.INVALID_FILTER);
        responses.findById(responseId).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND));
        var result = assets.findPage(responseId, page, size).map(mapper::toResponse);
        requireActive(family, clock.instant());
        return PageResponse.from(result);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioPresignedRequestResponse preview(PlayerPrincipal principal, UUID assetId) {
        var family = requireCurrentAdmin(principal);
        if (assetId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var asset = assets.lockCurrent(assetId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_ASSET_NOT_FOUND));
        var now = clock.instant();
        requireActive(family, now);
        if (now.isBefore(asset.getUpdatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        if (asset.getStatus() == AudioAssetStatus.DISABLED) throw new AppException(ErrorCode.AUDIO_ASSET_STATE_CONFLICT);
        var location = locations.findById(assetId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_LOCATION_UNAVAILABLE));
        if (!Objects.equals(location.getEndpoint(), properties.endpoint()) || !Objects.equals(location.getBucket(), properties.bucket())) {
            throw new AppException(ErrorCode.AUDIO_LOCATION_UNAVAILABLE);
        }
        var adapter = storage.getIfAvailable();
        if (adapter == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        // Static-credential presigning is local CPU work; no remote request under these locks.
        var signed = adapter.presignPreview(location);
        requireActive(family, clock.instant());
        return signingMapper.toResponse(signed);
    }

    private void requireActive(AuthSession family, Instant now) {
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(now)) throw denied();
    }

    private AuthSession requireCurrentAdmin(PlayerPrincipal principal) {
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
        return family;
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
}

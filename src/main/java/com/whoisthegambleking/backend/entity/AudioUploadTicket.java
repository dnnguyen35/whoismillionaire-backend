package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "audio_upload_tickets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AudioUploadTicket {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "uploaded_by_account_id", nullable = false, updatable = false)
    private Account uploadedByAccount;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "auth_session_id", nullable = false, updatable = false)
    private AuthSession authSession;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "advisor_response_id", nullable = false, updatable = false)
    private AdvisorResponse advisorResponse;
    @Column(name = "request_id", nullable = false, updatable = false)
    private UUID requestId;
    @Column(nullable = false, length = 255, updatable = false)
    private String endpoint;
    @Column(nullable = false, length = 63, updatable = false)
    private String bucket;
    @Column(name = "staging_key", nullable = false, length = 48, updatable = false)
    private String stagingKey;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AudioUploadTicketStatus status;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "completed_asset_id")
    private AudioAsset completedAsset;
    @Column(name = "completed_at")
    private Instant completedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Version
    @Column(nullable = false)
    private long revision;

    // Caller supplies Clock times and verifies fresh ADMIN/account/family ownership.
    public AudioUploadTicket(Account uploader, AuthSession family, AdvisorResponse response, UUID requestId,
                             String endpoint, String bucket, Instant now, Instant expiresAt) {
        this.uploadedByAccount = Objects.requireNonNull(uploader);
        this.authSession = Objects.requireNonNull(family);
        this.advisorResponse = Objects.requireNonNull(response);
        this.requestId = Objects.requireNonNull(requestId);
        this.endpoint = AudioAssetLocation.checkedEndpoint(endpoint);
        this.bucket = AudioAssetLocation.checkedBucket(bucket);
        this.createdAt = Objects.requireNonNull(now);
        this.expiresAt = Objects.requireNonNull(expiresAt);
        if (!expiresAt.isAfter(now)) throw new IllegalArgumentException("Upload expiry must follow creation");
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.stagingKey = "staging/" + id + ".mp3";
        this.status = AudioUploadTicketStatus.PENDING;
    }

    // File validation, authorization and atomic audit belong to the finalization service.
    public void complete(AudioAssetLocation location, Instant now) {
        Objects.requireNonNull(location);
        Objects.requireNonNull(now);
        var asset = location.getAsset();
        if (!asset.getAdvisorResponse().getId().equals(advisorResponse.getId())
                || !asset.getUploadedByAccount().getId().equals(uploadedByAccount.getId())
                || !endpoint.equals(location.getEndpoint()) || !bucket.equals(location.getBucket())) {
            throw new IllegalArgumentException("Upload result does not match ticket binding");
        }
        if (status == AudioUploadTicketStatus.COMPLETED) {
            if (!completedAsset.getId().equals(asset.getId())) throw new IllegalStateException("Upload already completed");
            return;
        }
        if (now.isBefore(createdAt) || !now.isBefore(expiresAt)
                || asset.getCreatedAt().isBefore(createdAt) || asset.getCreatedAt().isAfter(now)) {
            throw new IllegalStateException("Upload cannot complete at this time");
        }
        completedAsset = asset;
        completedAt = now;
        status = AudioUploadTicketStatus.COMPLETED;
    }
}

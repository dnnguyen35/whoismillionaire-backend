package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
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
@Table(name = "audio_assets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AudioAsset {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "advisor_response_id", nullable = false, updatable = false)
    private AdvisorResponse advisorResponse;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "upload_policy_id", nullable = false, updatable = false)
    private AudioUploadPolicy uploadPolicy;
    @Column(name = "storage_key", nullable = false, unique = true, length = 40, updatable = false)
    private String storageKey;
    @Column(name = "content_type", nullable = false, length = 32, updatable = false)
    private String contentType;
    @Column(name = "byte_size", nullable = false, updatable = false)
    private long byteSize;
    @Column(name = "accepted_max_bytes", nullable = false, updatable = false)
    private long acceptedMaxBytes;
    @Column(name = "duration_millis", nullable = false, updatable = false)
    private long durationMillis;
    @Column(name = "content_sha256", nullable = false, length = 64, updatable = false)
    private String contentSha256;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "uploaded_by_account_id", nullable = false, updatable = false)
    private Account uploadedByAccount;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AudioAssetStatus status;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "approved_by_account_id")
    private Account approvedByAccount;
    @Column(name = "approved_at")
    private Instant approvedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    @Column(nullable = false)
    private long revision;

    // Only finalized, server-verified metadata belongs here. File validation and review are separate services.
    public AudioAsset(AdvisorResponse response, AudioUploadPolicy policy, long byteSize,
                      long acceptedMaxBytes, long durationMillis, String contentSha256,
                      Account uploader, Instant now) {
        this(newIdentity(now), response, policy, byteSize, acceptedMaxBytes, durationMillis, contentSha256, uploader);
    }

    // The reserved identity is allocated from the caller's Clock before immutable object promotion.
    public AudioAsset(Identity identity, AdvisorResponse response, AudioUploadPolicy policy, long byteSize,
                      long acceptedMaxBytes, long durationMillis, String contentSha256, Account uploader) {
        Objects.requireNonNull(identity);
        if (acceptedMaxBytes <= 0 || byteSize <= 0 || byteSize > acceptedMaxBytes || durationMillis <= 0) {
            throw new IllegalArgumentException("Invalid accepted audio measurements");
        }
        if (contentSha256 == null || !contentSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid audio SHA-256");
        }
        this.advisorResponse = Objects.requireNonNull(response);
        this.uploadPolicy = Objects.requireNonNull(policy);
        this.uploadedByAccount = Objects.requireNonNull(uploader);
        this.createdAt = identity.createdAt();
        this.id = identity.id();
        this.storageKey = id + ".mp3";
        this.contentType = "audio/mpeg";
        this.byteSize = byteSize;
        this.acceptedMaxBytes = acceptedMaxBytes;
        this.durationMillis = durationMillis;
        this.contentSha256 = contentSha256;
        this.status = AudioAssetStatus.DRAFT;
        this.updatedAt = createdAt;
    }

    public void approve(Account reviewer, Instant now) {
        Objects.requireNonNull(reviewer);
        Objects.requireNonNull(now);
        if (status != AudioAssetStatus.DRAFT || now.isBefore(updatedAt)) {
            throw new IllegalStateException("Audio cannot be approved in this state or time");
        }
        status = AudioAssetStatus.APPROVED;
        approvedByAccount = reviewer;
        approvedAt = now;
        updatedAt = now;
    }

    public void disable(Instant now) {
        Objects.requireNonNull(now);
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Audio update precedes last update");
        status = AudioAssetStatus.DISABLED;
        updatedAt = now;
    }

    public static Identity newIdentity(Instant now) {
        Objects.requireNonNull(now);
        return new Identity(UuidCreator.getTimeOrderedEpoch(now), now);
    }

    public static final class Identity {
        private final UUID id;
        private final Instant createdAt;

        private Identity(UUID id, Instant createdAt) { this.id = id; this.createdAt = createdAt; }
        public UUID id() { return id; }
        public Instant createdAt() { return createdAt; }
    }
}

package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
@Table(name = "audio_upload_policies")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AudioUploadPolicy {
    public static final String POLICY_KEY = "AUDIO_UPLOAD";

    @Id
    private UUID id;
    @Column(name = "policy_key", nullable = false, unique = true, length = 16, updatable = false)
    private String policyKey;
    @Column(name = "max_upload_bytes", nullable = false)
    private long maxUploadBytes;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by_account_id", nullable = false, updatable = false)
    private Account createdByAccount;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "updated_by_account_id", nullable = false)
    private Account updatedByAccount;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    @Column(nullable = false)
    private long revision;

    // The service supplies its Clock time, verifies ADMIN/ceiling and creates the policy explicitly.
    public AudioUploadPolicy(long maxUploadBytes, Account creator, Instant now) {
        if (maxUploadBytes <= 0) throw new IllegalArgumentException("Upload limit must be positive");
        this.createdByAccount = Objects.requireNonNull(creator);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.policyKey = POLICY_KEY;
        this.maxUploadBytes = maxUploadBytes;
        this.updatedByAccount = creator;
        this.updatedAt = now;
    }

    public void changeMaxUploadBytes(long maxUploadBytes, Account updater, Instant now) {
        Objects.requireNonNull(updater);
        Objects.requireNonNull(now);
        if (maxUploadBytes <= 0 || now.isBefore(updatedAt)) {
            throw new IllegalArgumentException("Invalid upload policy update");
        }
        if (this.maxUploadBytes == maxUploadBytes) return;
        this.maxUploadBytes = maxUploadBytes;
        this.updatedByAccount = updater;
        this.updatedAt = now;
    }
}

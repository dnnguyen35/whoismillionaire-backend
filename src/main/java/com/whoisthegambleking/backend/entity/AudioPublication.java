package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "audio_publications")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AudioPublication {
    @Id
    @Column(name = "id")
    private UUID id;
    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "id", nullable = false, updatable = false)
    private AdvisorResponse advisorResponse;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "audio_asset_id")
    private AudioAsset asset;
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

    // Shared primary key preserves the exact response identity, including historical UUIDv4 values.
    public AudioPublication(AdvisorResponse response, Account actor, Instant now) {
        advisorResponse = Objects.requireNonNull(response);
        id = Objects.requireNonNull(response.getId());
        updatedByAccount = Objects.requireNonNull(actor);
        createdAt = Objects.requireNonNull(now);
        updatedAt = now;
    }

    public void publish(AudioAsset selected, Account actor, Instant now) {
        Objects.requireNonNull(selected);
        if (!id.equals(selected.getAdvisorResponse().getId()) || selected.getStatus() != AudioAssetStatus.APPROVED
                || selected.getApprovedAt() == null || now.isBefore(selected.getApprovedAt())) {
            throw new IllegalArgumentException("Audio is not approved for this response");
        }
        update(actor, now);
        asset = selected;
    }

    public void clear(Account actor, Instant now) {
        update(actor, now);
        asset = null;
    }

    private void update(Account actor, Instant now) {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(now);
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Publication update precedes last update");
        updatedByAccount = actor;
        updatedAt = now;
    }
}

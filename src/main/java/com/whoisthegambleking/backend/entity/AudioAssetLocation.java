package com.whoisthegambleking.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "audio_asset_locations")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AudioAssetLocation {
    @Id
    private UUID id;
    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "id", nullable = false, updatable = false)
    private AudioAsset asset;
    @Column(nullable = false, length = 8, updatable = false)
    private String provider;
    @Column(nullable = false, length = 255, updatable = false)
    private String endpoint;
    @Column(nullable = false, length = 63, updatable = false)
    private String bucket;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // Shared primary key preserves the audio identity; credentials/URLs never belong here.
    public AudioAssetLocation(AudioAsset asset, String endpoint, String bucket) {
        this.asset = Objects.requireNonNull(asset);
        this.id = asset.getId();
        this.provider = "R2";
        this.endpoint = checkedEndpoint(endpoint);
        this.bucket = checkedBucket(bucket);
        this.createdAt = asset.getCreatedAt();
    }

    static String checkedEndpoint(String endpoint) {
        Objects.requireNonNull(endpoint);
        var uri = URI.create(endpoint);
        if (endpoint.length() > 255 || !"https".equals(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !uri.getRawPath().equals("/"))) {
            throw new IllegalArgumentException("Invalid private storage endpoint");
        }
        return endpoint;
    }

    static String checkedBucket(String bucket) {
        Objects.requireNonNull(bucket);
        if (bucket.isBlank() || bucket.length() > 63 || !bucket.equals(bucket.trim())) {
            throw new IllegalArgumentException("Invalid private storage bucket");
        }
        return bucket;
    }
}

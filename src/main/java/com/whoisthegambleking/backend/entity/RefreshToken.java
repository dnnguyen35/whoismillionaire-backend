package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Entity
@Table(name = "refresh_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RefreshToken {
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "family_id", nullable = false, updatable = false)
    private AuthSession family;
    @Column(nullable = false, updatable = false)
    private long generation;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "credential_hash", nullable = false, updatable = false, length = 64, columnDefinition = "char(64)")
    private String credentialHash;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "used_at")
    private Instant usedAt;

    // Services supply Clock time, hash the credential and check family eligibility.
    public RefreshToken(AuthSession family, long generation, String credentialHash, Instant now) {
        this.family = Objects.requireNonNull(family);
        this.createdAt = Objects.requireNonNull(now);
        if (generation < 0 || credentialHash == null || !HASH.matcher(credentialHash).matches()) {
            throw new IllegalArgumentException("Invalid refresh token metadata");
        }
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.generation = generation;
        this.credentialHash = credentialHash;
    }

    public void markUsed(Instant now) {
        Objects.requireNonNull(now);
        if (usedAt != null) {
            throw new IllegalStateException("Refresh token is already used");
        }
        if (now.isBefore(createdAt)) {
            throw new IllegalArgumentException("Refresh token use precedes creation time");
        }
        usedAt = now;
    }
}

package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.PrincipalType;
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
@Table(name = "auth_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthSession {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "player_id", nullable = false, updatable = false)
    private Player player;
    @Enumerated(EnumType.STRING)
    @Column(name = "principal_type", nullable = false, length = 8, updatable = false)
    private PrincipalType principalType;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Version
    @Column(nullable = false)
    private long revision;

    // Services supply Clock time and verify current guest/account eligibility.
    public AuthSession(Player player, PrincipalType principalType, Instant now, Instant expiresAt) {
        this.player = Objects.requireNonNull(player);
        this.principalType = Objects.requireNonNull(principalType);
        this.createdAt = Objects.requireNonNull(now);
        this.expiresAt = Objects.requireNonNull(expiresAt);
        if (!expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("Session expiry must follow creation time");
        }
        this.id = UuidCreator.getTimeOrderedEpoch(now);
    }

    public boolean isActive(Instant now) {
        Objects.requireNonNull(now);
        return revokedAt == null && !now.isBefore(createdAt) && now.isBefore(expiresAt);
    }

    public void revoke(Instant now) {
        Objects.requireNonNull(now);
        if (now.isBefore(createdAt)) {
            throw new IllegalArgumentException("Session revocation time precedes creation time");
        }
        if (revokedAt == null) {
            revokedAt = now;
        }
    }
}

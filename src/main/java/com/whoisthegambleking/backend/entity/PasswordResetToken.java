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

@Entity
@Table(name = "password_reset_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PasswordResetToken {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false, updatable = false)
    private Account account;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "credential_hash", nullable = false, updatable = false, length = 64, columnDefinition = "char(64)")
    private String credentialHash;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false) private Instant expiresAt;
    @Column(name = "consumed_at") private Instant consumedAt;

    public PasswordResetToken(Account account, String hash, Instant now, Instant expiresAt) {
        this.account = Objects.requireNonNull(account);
        if (hash == null || !hash.matches("[0-9a-f]{64}") || !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("Invalid reset metadata");
        }
        id = UuidCreator.getTimeOrderedEpoch(now);
        credentialHash = hash;
        createdAt = now;
        this.expiresAt = expiresAt;
    }

    public boolean isActive(Instant now) { return consumedAt == null && !now.isBefore(createdAt) && now.isBefore(expiresAt); }
    public void consume(Instant now) {
        if (now.isBefore(createdAt)) throw new IllegalArgumentException("Reset consumption precedes creation");
        if (consumedAt == null) consumedAt = now;
    }
}

package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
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
@Table(name = "password_mail_outbox")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PasswordMailOutbox {
    @Id private UUID id;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reset_token_id", nullable = false, updatable = false)
    private PasswordResetToken resetToken;
    @Column(name = "encrypted_credential", length = 256) private String encryptedCredential;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "next_attempt_at", nullable = false) private Instant nextAttemptAt;
    @Column(nullable = false) private int attempts;
    @Column(name = "delivered_at") private Instant deliveredAt;
    @Version @Column(nullable = false) private long revision;

    public PasswordMailOutbox(PasswordResetToken token, String encryptedCredential, Instant now) {
        resetToken = Objects.requireNonNull(token);
        this.encryptedCredential = Objects.requireNonNull(encryptedCredential);
        id = UuidCreator.getTimeOrderedEpoch(now);
        createdAt = now;
        nextAttemptAt = now;
    }

    public int claim(Instant now) {
        if (deliveredAt != null || attempts >= 5 || now.isBefore(nextAttemptAt)) throw new IllegalStateException("Mail is not due");
        attempts++;
        nextAttemptAt = now.plusSeconds(30L * attempts);
        return attempts;
    }

    public void delivered(int attempt, Instant now) {
        if (attempts == attempt && deliveredAt == null) {
            if (now.isBefore(createdAt)) throw new IllegalArgumentException("Mail delivery precedes creation");
            deliveredAt = now;
            encryptedCredential = null;
        }
    }
}

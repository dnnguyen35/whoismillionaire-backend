package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Account {
    @Id
    private UUID id;
    @Column(nullable = false, unique = true, length = 254)
    private String email;
    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AccountRole role;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AccountStatus status;
    @Version
    @Column(nullable = false)
    private long revision;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "password_changed_at", nullable = false)
    private Instant passwordChangedAt;

    @Column(name = "signup_id", unique = true, updatable = false)
    private UUID signupId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "signup_owner_hash", length = 64, columnDefinition = "char(64)", updatable = false)
    private String signupOwnerHash;
    @Column(name = "email_verified_at", updatable = false)
    private Instant emailVerifiedAt;

    public void recordVerifiedSignup(UUID signupId, String ownerHash, Instant now) {
        if (this.signupId != null || signupId == null || ownerHash == null || !ownerHash.matches("[0-9a-f]{64}")
                || now == null || now.isBefore(createdAt)) throw new IllegalArgumentException("Invalid verified signup receipt");
        this.signupId = signupId;
        this.signupOwnerHash = ownerHash;
        this.emailVerifiedAt = now;
    }

    // Normalization and password encoding belong to the registration service.
    public Account(String normalizedEmail, String passwordHash, AccountRole role, Instant now) {
        this.email = Objects.requireNonNull(normalizedEmail);
        this.passwordHash = Objects.requireNonNull(passwordHash);
        this.role = Objects.requireNonNull(role);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.status = AccountStatus.ACTIVE;
        this.updatedAt = now;
        this.passwordChangedAt = now;
    }
    public void changePassword(String hash, Instant now) {
        Objects.requireNonNull(hash);
        Objects.requireNonNull(now);
        if (hash.isBlank() || now.isBefore(updatedAt)) throw new IllegalArgumentException("Invalid password update");
        passwordHash = hash;
        passwordChangedAt = now;
        updatedAt = now;
    }
    public void changeStatus(AccountStatus status, Instant now) {
        Objects.requireNonNull(status);
        Objects.requireNonNull(now);
        if (this.status == status) return;
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Account status update precedes last update");
        this.status = status;
        updatedAt = now;
    }
}

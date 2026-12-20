package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.AvatarCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
@Table(name = "players")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Player {
    @Id
    private UUID id;
    @OneToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "account_id", unique = true)
    private Account account;
    @Column(nullable = false, length = 40)
    private String nickname;
    @Enumerated(EnumType.STRING)
    @Column(name = "avatar_code", nullable = false, length = 16)
    private AvatarCode avatarCode;
    @Version
    @Column(nullable = false)
    private long revision;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Player(String nickname, AvatarCode avatarCode, Instant now) {
        this.nickname = Objects.requireNonNull(nickname);
        this.avatarCode = Objects.requireNonNull(avatarCode);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.updatedAt = now;
    }

    public void updateProfile(String nickname, AvatarCode avatarCode, Instant now) {
        Objects.requireNonNull(nickname);
        Objects.requireNonNull(avatarCode);
        Objects.requireNonNull(now);
        if (this.nickname.equals(nickname) && this.avatarCode == avatarCode) {
            return;
        }
        if (now.isBefore(updatedAt)) {
            throw new IllegalArgumentException("Profile update time precedes the last player update");
        }
        this.nickname = nickname;
        this.avatarCode = avatarCode;
        this.updatedAt = now;
    }

    public void linkAccount(Account account, Instant now) {
        Objects.requireNonNull(account);
        Objects.requireNonNull(now);
        if (this.account != null) {
            throw new IllegalStateException("Player already has an account");
        }
        if (now.isBefore(updatedAt)) {
            throw new IllegalArgumentException("Account link time precedes the last player update");
        }
        this.account = account;
        this.updatedAt = now;
    }
}

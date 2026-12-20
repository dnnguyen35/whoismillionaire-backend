package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "advisors")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Advisor {
    @Id
    private UUID id;
    @Column(name = "display_name", nullable = false, length = 100)
    private String displayName;
    @Column(nullable = false)
    private boolean enabled;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    @Column(nullable = false)
    private long revision;

    public void changeEnabled(boolean enabled, Instant now) {
        Objects.requireNonNull(now);
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Advisor update precedes last update");
        this.enabled = enabled;
        this.updatedAt = now;
    }

    public Advisor(String displayName, Instant now) {
        this.displayName = Objects.requireNonNull(displayName);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.updatedAt = now;
        this.enabled = true;
    }
}

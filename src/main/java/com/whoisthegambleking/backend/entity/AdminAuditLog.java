package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "admin_audit_logs")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdminAuditLog {
    @Id
    private UUID id;
    @Column(nullable = false, length = 100)
    private String actorId;
    @Column(nullable = false, length = 100)
    private String action;
    @Column(length = 200)
    private String targetId;
    @Column(nullable = false, length = 1000)
    private String summary;
    @Column(nullable = false)
    private Instant createdAt;

    public AdminAuditLog(String actorId, String action, String targetId, String summary, Instant now) {
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.actorId = actorId;
        this.action = action;
        this.targetId = targetId;
        this.summary = summary;
        this.createdAt = now;
    }
}

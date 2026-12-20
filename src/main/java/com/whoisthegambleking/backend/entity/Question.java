package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.enums.QuestionStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.Instant;

@Entity
@Table(name = "questions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Question {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "source_id", nullable = false, unique = true, length = 100)
    private String sourceId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16)
    private QuestionStatus status;
    @Column(nullable = false)
    private int currentVersion;
    @Version
    private long revision;
    @Column(nullable = false, updatable = false)
    private Instant createdAt;
    @Column(nullable = false)
    private Instant updatedAt;

    public Question(String sourceId, Instant now) {
        this.sourceId = sourceId;
        this.status = QuestionStatus.DRAFT;
        this.currentVersion = 1;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void nextVersion(Instant now) {
        this.currentVersion = Math.incrementExact(currentVersion);
        this.status = QuestionStatus.DRAFT;
        this.updatedAt = now;
    }

    public void changeStatus(QuestionStatus status, Instant now) {
        this.status = status;
        this.updatedAt = now;
    }
}

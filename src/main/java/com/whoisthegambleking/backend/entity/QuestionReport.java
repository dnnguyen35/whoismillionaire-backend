package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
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

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Submission columns are immutable; authorized moderation belongs to a service. */
@Entity
@Table(name = "question_reports")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class QuestionReport {
    @Id
    private UUID id;
    @Column(name = "player_id", nullable = false, updatable = false)
    private UUID playerId;
    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;
    @Column(name = "question_number", nullable = false, updatable = false)
    private int questionNumber;
    @Column(name = "question_version_id", nullable = false, updatable = false)
    private UUID questionVersionId;
    @Column(name = "encounter_command_id", nullable = false, updatable = false)
    private UUID encounterCommandId;
    @Column(name = "encounter_action", nullable = false, updatable = false, length = 24)
    private String encounterAction;
    @Column(name = "request_id", nullable = false, updatable = false)
    private UUID requestId;
    @Column(name = "description", nullable = false, updatable = false, length = 2000)
    private String description;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 9)
    private QuestionReportStatus status;
    @Column(name = "reviewed_at")
    private Instant reviewedAt;
    @Column(name = "reviewer_player_id")
    private UUID reviewerPlayerId;
    @Column(name = "review_note", length = 1000)
    private String reviewNote;
    @Version
    @Column(nullable = false)
    private long revision;

    /** Caller supplies normalized description, saved encounter identity and injected Clock time. */
    public QuestionReport(UUID playerId, UUID sessionId, int questionNumber, UUID questionVersionId,
            UUID encounterCommandId, UUID requestId, String description, Instant now) {
        this.createdAt = Objects.requireNonNull(now);
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.playerId = Objects.requireNonNull(playerId);
        this.sessionId = Objects.requireNonNull(sessionId);
        if (questionNumber < 1 || questionNumber > 100) throw new IllegalArgumentException("Invalid question number");
        this.questionNumber = questionNumber;
        this.questionVersionId = Objects.requireNonNull(questionVersionId);
        this.encounterCommandId = Objects.requireNonNull(encounterCommandId);
        this.encounterAction = "OPEN_QUESTION";
        this.requestId = Objects.requireNonNull(requestId);
        Objects.requireNonNull(description);
        if (description.isBlank() || description.length() > 2000 || !description.equals(description.strip())) {
            throw new IllegalArgumentException("Description must be normalized and bounded");
        }
        this.description = description;
        this.status = QuestionReportStatus.OPEN;
    }
    /** Service authorizes, checks expected revision and supplies normalized note/Clock time. */
    public void review(QuestionReportStatus target, UUID reviewer, String note, Instant now) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(reviewer);
        Objects.requireNonNull(note);
        Objects.requireNonNull(now);
        if (status != QuestionReportStatus.OPEN || target == QuestionReportStatus.OPEN) {
            throw new IllegalStateException("Report cannot be reviewed in this state");
        }
        if (note.isBlank() || note.length() > 1000 || !note.equals(note.strip()) || now.isBefore(createdAt)) {
            throw new IllegalArgumentException("Review note/time is invalid");
        }
        this.status = target;
        this.reviewerPlayerId = reviewer;
        this.reviewNote = note;
        this.reviewedAt = now;
    }

}

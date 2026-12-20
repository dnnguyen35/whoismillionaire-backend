package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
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
@Table(name = "advisor_responses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdvisorResponse {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "advisor_id", nullable = false, updatable = false)
    private Advisor advisor;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "question_version_id", nullable = false, updatable = false)
    private QuestionVersion questionVersion;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private AdvisorResponseRole role;
    @Column(name = "suggested_option", nullable = false, length = 1, updatable = false)
    private String suggestedOption;
    @Column(name = "content_text", nullable = false, length = 4000, updatable = false)
    private String contentText;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AdvisorResponseStatus status;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "approved_by_account_id")
    private Account approvedByAccount;
    @Column(name = "approved_at")
    private Instant approvedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    @Column(nullable = false)
    private long revision;

    public void approve(Account reviewer, Instant now) {
        Objects.requireNonNull(reviewer);
        Objects.requireNonNull(now);
        if (status != AdvisorResponseStatus.DRAFT || now.isBefore(updatedAt)) {
            throw new IllegalStateException("Response cannot be approved in this state or time");
        }
        status = AdvisorResponseStatus.APPROVED;
        approvedByAccount = reviewer;
        approvedAt = now;
        updatedAt = now;
    }

    public void disable(Instant now) {
        Objects.requireNonNull(now);
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Response update precedes last update");
        status = AdvisorResponseStatus.DISABLED;
        updatedAt = now;
    }

    // Content changes create a new identity. Review transitions belong to the admin service.
    public AdvisorResponse(Advisor advisor, QuestionVersion questionVersion, AdvisorResponseRole role,
                           String suggestedOption, String contentText, Instant now) {
        this.advisor = Objects.requireNonNull(advisor);
        this.questionVersion = Objects.requireNonNull(questionVersion);
        this.role = Objects.requireNonNull(role);
        this.suggestedOption = Objects.requireNonNull(suggestedOption);
        this.contentText = Objects.requireNonNull(contentText);
        this.createdAt = Objects.requireNonNull(now);
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.updatedAt = now;
        this.status = AdvisorResponseStatus.DRAFT;
    }
}

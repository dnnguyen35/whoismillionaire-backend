package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** Accepted original suggestion. Content revisions and later game state never replace this binding. */
@Entity
@Immutable
@Table(name = "game_phone_friend_uses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GamePhoneFriendUse {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;
    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;
    @Column(name = "question_number", nullable = false, updatable = false)
    private int questionNumber;
    @Column(name = "question_version_id", nullable = false, updatable = false)
    private UUID questionVersionId;
    @Column(name = "timer_enabled", nullable = false, updatable = false)
    private boolean timerEnabled;
    @Column(name = "advisor_id", nullable = false, updatable = false)
    private UUID advisorId;
    @Column(name = "response_id", nullable = false, updatable = false)
    private UUID responseId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private AdvisorResponseRole role;
    @Column(name = "suggested_option", nullable = false, length = 1, updatable = false)
    private String suggestedOption;
    @Column(name = "used_at", nullable = false, updatable = false)
    private Instant usedAt;

    // Caller verifies current eligibility and supplies the saved question version and injected Clock time.
    public GamePhoneFriendUse(GameSession game, UUID questionVersionId, AdvisorResponse response, Instant now) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null) {
            throw new IllegalStateException("Only an active question can phone a friend");
        }
        this.questionVersionId = Objects.requireNonNull(questionVersionId);
        if (!questionVersionId.equals(response.getQuestionVersion().getId())
                || response.getRole() != AdvisorResponseRole.PHONE_A_FRIEND) {
            throw new IllegalArgumentException("Phone response must match the saved question version and role");
        }
        id = UuidCreator.getTimeOrderedEpoch(now);
        sessionId = game.getId();
        questionNumber = game.getCurrentQuestionNumber();
        timerEnabled = game.isTimerEnabled();
        advisorId = response.getAdvisor().getId();
        responseId = response.getId();
        role = response.getRole();
        suggestedOption = response.getSuggestedOption();
        usedAt = now.truncatedTo(ChronoUnit.MICROS);
    }
}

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
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Exactly three ordered, distinct experts. Accepted content bindings never change on reload. */
@Entity
@Immutable
@Table(name = "game_expert_panel_uses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameExpertPanelUse {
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
    @Column(name = "advisor_one_id", nullable = false, updatable = false)
    private UUID advisorOneId;
    @Column(name = "response_one_id", nullable = false, updatable = false)
    private UUID responseOneId;
    @Column(name = "suggested_option_one", nullable = false, length = 1, updatable = false)
    private String suggestedOptionOne;
    @Column(name = "advisor_two_id", nullable = false, updatable = false)
    private UUID advisorTwoId;
    @Column(name = "response_two_id", nullable = false, updatable = false)
    private UUID responseTwoId;
    @Column(name = "suggested_option_two", nullable = false, length = 1, updatable = false)
    private String suggestedOptionTwo;
    @Column(name = "advisor_three_id", nullable = false, updatable = false)
    private UUID advisorThreeId;
    @Column(name = "response_three_id", nullable = false, updatable = false)
    private UUID responseThreeId;
    @Column(name = "suggested_option_three", nullable = false, length = 1, updatable = false)
    private String suggestedOptionThree;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private AdvisorResponseRole role;
    @Column(name = "used_at", nullable = false, updatable = false)
    private Instant usedAt;

    // Caller verifies current eligibility and supplies the saved question version and injected Clock time.
    public GameExpertPanelUse(GameSession game, UUID questionVersionId, List<AdvisorResponse> responses, Instant now) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null) {
            throw new IllegalStateException("Only an active question can ask experts");
        }
        this.questionVersionId = Objects.requireNonNull(questionVersionId);
        var panel = List.copyOf(responses);
        if (panel.size() != 3 || panel.stream().map(r -> r.getAdvisor().getId()).distinct().count() != 3) {
            throw new IllegalArgumentException("A panel requires exactly three distinct advisors");
        }
        for (var response : panel) {
            if (!questionVersionId.equals(response.getQuestionVersion().getId())
                    || response.getRole() != AdvisorResponseRole.ASK_EXPERTS) {
                throw new IllegalArgumentException("Expert response must match the saved question version and role");
            }
        }
        id = UuidCreator.getTimeOrderedEpoch(now);
        sessionId = game.getId();
        questionNumber = game.getCurrentQuestionNumber();
        timerEnabled = game.isTimerEnabled();
        role = AdvisorResponseRole.ASK_EXPERTS;
        advisorOneId = panel.get(0).getAdvisor().getId();
        responseOneId = panel.get(0).getId();
        suggestedOptionOne = panel.get(0).getSuggestedOption();
        advisorTwoId = panel.get(1).getAdvisor().getId();
        responseTwoId = panel.get(1).getId();
        suggestedOptionTwo = panel.get(1).getSuggestedOption();
        advisorThreeId = panel.get(2).getAdvisor().getId();
        responseThreeId = panel.get(2).getId();
        suggestedOptionThree = panel.get(2).getSuggestedOption();
        usedAt = now.truncatedTo(ChronoUnit.MICROS);
    }
}

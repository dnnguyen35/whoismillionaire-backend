package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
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

/** Internal finalization snapshot. Caller authorizes, evaluates and scores under the owned session lock. */
@Entity
@Immutable
@Table(name = "game_answers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameAnswer {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;
    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;
    @Column(name = "question_number", nullable = false, updatable = false)
    private int questionNumber;
    @Column(name = "selected_option", length = 1, updatable = false)
    private String selectedOption;
    @Column(name = "correct_option", nullable = false, length = 1, updatable = false)
    private String correctOption;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private GameAnswerOutcome outcome;
    @Column(name = "timer_enabled", nullable = false, updatable = false)
    private boolean timerEnabled;
    @Column(name = "answer_started_at", nullable = false, updatable = false)
    private Instant answerStartedAt;
    @Column(name = "expires_at", updatable = false)
    private Instant expiresAt;
    @Column(name = "answered_at", nullable = false, updatable = false)
    private Instant answeredAt;
    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;
    @Column(nullable = false, updatable = false)
    private long score;
    @Column(name = "guaranteed_score", nullable = false, updatable = false)
    private long guaranteedScore;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private GameSessionPhase phase;
    @Column(nullable = false, updatable = false)
    private boolean won;

    // Correctness, saved-rule scoring and deadline decisions belong to the transactional service.
    public GameAnswer(GameSession game, String selectedOption, String correctOption, GameAnswerOutcome outcome,
                      long score, long guaranteedScore, boolean won, Instant now) {
        this(game, selectedOption, correctOption, outcome, score, guaranteedScore, won, now, now);
    }

    // Future automatic timeouts retain their deadline as event time; caller supplies fresh Clock recording time for the ID.
    public GameAnswer(GameSession game, String selectedOption, String correctOption, GameAnswerOutcome outcome,
                      long score, long guaranteedScore, boolean won, Instant answeredAt, Instant recordedAt) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null) {
            throw new IllegalStateException("Only an active question can receive a final answer");
        }
        Objects.requireNonNull(answeredAt);
        Objects.requireNonNull(recordedAt);
        if (recordedAt.isBefore(answeredAt)) throw new IllegalArgumentException("Recording time precedes answer time");
        this.id = UuidCreator.getTimeOrderedEpoch(recordedAt);
        this.sessionId = game.getId();
        this.questionNumber = game.getCurrentQuestionNumber();
        this.selectedOption = selectedOption;
        this.correctOption = Objects.requireNonNull(correctOption);
        this.outcome = Objects.requireNonNull(outcome);
        this.timerEnabled = game.isTimerEnabled();
        this.answerStartedAt = game.getAnswerStartedAt();
        this.expiresAt = game.getExpiresAt();
        this.answeredAt = answeredAt.truncatedTo(ChronoUnit.MICROS);
        this.recordedAt = recordedAt.truncatedTo(ChronoUnit.MICROS);
        this.score = score;
        this.guaranteedScore = guaranteedScore;
        this.phase = outcome == GameAnswerOutcome.CORRECT && !won
                ? GameSessionPhase.BETWEEN_QUESTIONS : GameSessionPhase.FINISHED;
        this.won = won;
    }
}

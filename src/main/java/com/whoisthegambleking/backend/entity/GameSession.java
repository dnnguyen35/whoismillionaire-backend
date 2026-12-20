package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "game_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameSession {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "player_id", nullable = false, updatable = false)
    private Player player;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rule_set_id", nullable = false, updatable = false)
    private GameRuleSet ruleSet;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private GameMode mode;
    @Column(name = "timer_enabled", nullable = false, updatable = false)
    private boolean timerEnabled;
    @Column(name = "create_request_id", nullable = false, updatable = false)
    private UUID createRequestId;
    @Column(name = "active_player_id", unique = true)
    private UUID activePlayerId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private GameSessionPhase phase = GameSessionPhase.CREATED;
    @Column(name = "current_question_number")
    private Integer currentQuestionNumber;
    @Column(name = "presented_at")
    private Instant presentedAt;
    @Column(name = "presentation_expires_at")
    private Instant presentationExpiresAt;
    @Column(name = "answer_started_at")
    private Instant answerStartedAt;
    @Column(name = "expires_at")
    private Instant expiresAt;
    @Column(nullable = false)
    private long score;
    @Column(name = "guaranteed_score", nullable = false)
    private long guaranteedScore;
    @Column(name = "last_answered_at")
    private Instant lastAnsweredAt;
    @Column(name = "inactivity_expires_at")
    private Instant inactivityExpiresAt;
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private GameSessionResult result;
    @Column(name = "finished_at")
    private Instant finishedAt;
    @Version
    @Column(nullable = false)
    private long revision;
    @Getter(AccessLevel.NONE)
    @OneToMany(mappedBy = "session", cascade = CascadeType.PERSIST)
    @OrderBy("questionNumber ASC")
    @Immutable
    private List<GameSessionQuestion> questions = new ArrayList<>();

    // Caller validates identity, rule eligibility and selection inside its creation transaction.
    public GameSession(Player player, GameRuleSet ruleSet, boolean timerEnabled, UUID createRequestId,
                       List<QuestionSelectionCandidate> selected, Instant now) {
        this.player = Objects.requireNonNull(player);
        this.ruleSet = Objects.requireNonNull(ruleSet);
        this.createRequestId = Objects.requireNonNull(createRequestId);
        this.createdAt = persistedTime(now);
        var snapshot = List.copyOf(selected);
        if (snapshot.size() != ruleSet.getQuestionCount()) {
            throw new IllegalArgumentException("Selected question count must match the saved rule");
        }
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.mode = GameMode.CHALLENGE;
        this.timerEnabled = timerEnabled;
        this.activePlayerId = Objects.requireNonNull(player.getId());
        for (int index = 0; index < snapshot.size(); index++) {
            var candidate = snapshot.get(index);
            questions.add(new GameSessionQuestion(this, index + 1, candidate.questionId(), candidate.versionId(), now));
        }
    }

    public List<GameSessionQuestion> getQuestions() { return Collections.unmodifiableList(questions); }

    // Services authorize, choose the current question and calculate times from the saved rule/Clock.
    public void present(int questionNumber, Instant startedAt, Instant presentationDeadline) {
        if ((phase != GameSessionPhase.CREATED && phase != GameSessionPhase.BETWEEN_QUESTIONS) || activePlayerId == null) {
            throw new IllegalStateException("Only a new game or a game between questions can open a question");
        }
        Instant start = persistedTime(startedAt);
        Instant deadline = persistedTime(presentationDeadline);
        if (questionNumber < 1 || questionNumber > ruleSet.getQuestionCount()
                || start.isBefore(createdAt) || !deadline.isAfter(start)
                || (phase == GameSessionPhase.BETWEEN_QUESTIONS
                    && (questionNumber != currentQuestionNumber + 1 || start.isBefore(lastAnsweredAt)))) {
            throw new IllegalArgumentException("Invalid current question or presentation window");
        }
        currentQuestionNumber = questionNumber;
        presentedAt = start;
        presentationExpiresAt = deadline;
        answerStartedAt = null;
        expiresAt = null;
        inactivityExpiresAt = null;
        phase = GameSessionPhase.PRESENTING;
    }

    public void startAnswering(Instant startedAt, Instant answerDeadline) {
        if (phase != GameSessionPhase.PRESENTING || activePlayerId == null) {
            throw new IllegalStateException("Only an active presentation can start answering");
        }
        Instant start = persistedTime(startedAt);
        Instant deadline = answerDeadline == null ? null : persistedTime(answerDeadline);
        if (start.isBefore(presentedAt) || start.isAfter(presentationExpiresAt)
                || (timerEnabled ? deadline == null || !deadline.isAfter(start) : deadline != null)) {
            throw new IllegalArgumentException("Invalid answer activation or deadline");
        }
        answerStartedAt = start;
        expiresAt = deadline;
        phase = GameSessionPhase.QUESTION_ACTIVE;
    }

    // Service checks unused lifeline, eligibility and current time while holding this session's lock.
    public void extendPhoneFriendDeadline() {
        if (phase != GameSessionPhase.QUESTION_ACTIVE || activePlayerId == null) {
            throw new IllegalStateException("Only an active answer window can use phone assistance");
        }
        if (timerEnabled) expiresAt = Objects.requireNonNull(expiresAt).plusSeconds(30);
    }

    // Service verifies first use and all three approved responses under the owned session lock.
    public void extendExpertPanelDeadline() {
        if (phase != GameSessionPhase.QUESTION_ACTIVE || activePlayerId == null) {
            throw new IllegalStateException("Only an active answer window can ask experts");
        }
        if (timerEnabled) expiresAt = Objects.requireNonNull(expiresAt).plusSeconds(60);
    }

    // Caller has evaluated the frozen answer and saved rules while holding this session's write lock.
    public void applyAnswer(GameAnswer answer) {
        if (phase != GameSessionPhase.QUESTION_ACTIVE || activePlayerId == null
                || !id.equals(answer.getSessionId()) || currentQuestionNumber != answer.getQuestionNumber()
                || timerEnabled != answer.isTimerEnabled()
                || !Objects.equals(answerStartedAt, answer.getAnswerStartedAt())
                || !Objects.equals(expiresAt, answer.getExpiresAt())
                || answer.getAnsweredAt().isBefore(answerStartedAt)) {
            throw new IllegalStateException("Answer must finalize this active question and its saved window");
        }
        score = answer.getScore();
        guaranteedScore = answer.getGuaranteedScore();
        lastAnsweredAt = answer.getAnsweredAt();
        phase = answer.getPhase();
        inactivityExpiresAt = phase == GameSessionPhase.BETWEEN_QUESTIONS
                ? lastAnsweredAt.plusSeconds(ruleSet.getInactivitySeconds()) : null;
        if (phase == GameSessionPhase.FINISHED) {
            result = answer.isWon() ? GameSessionResult.WON : GameSessionResult.LOST;
            finishedAt = lastAnsweredAt;
            activePlayerId = null;
        }
    }

    // Caller has decided the saved inactivity deadline is due under this session's write lock.
    public void finishInactivity(Instant effectiveAt) {
        if (phase != GameSessionPhase.BETWEEN_QUESTIONS || activePlayerId == null
                || inactivityExpiresAt == null || !inactivityExpiresAt.equals(effectiveAt)) {
            throw new IllegalStateException("Inactivity must finalize the saved between-question window");
        }
        score = guaranteedScore;
        result = GameSessionResult.INACTIVITY;
        finishedAt = inactivityExpiresAt;
        activePlayerId = null;
        phase = GameSessionPhase.FINISHED;
    }

    // Caller authorizes, locks and applies the stop/abandon policy after reconciling due lifecycle events.
    public void finishStopped(Instant now) {
        if (phase != GameSessionPhase.BETWEEN_QUESTIONS) {
            throw new IllegalStateException("Only a game between questions can stop");
        }
        finishExit(GameSessionResult.STOPPED, now);
    }

    public void finishAbandoned(Instant now) {
        finishExit(GameSessionResult.ABANDONED, now);
    }

    private void finishExit(GameSessionResult exitResult, Instant now) {
        if (phase == GameSessionPhase.FINISHED || activePlayerId == null) {
            throw new IllegalStateException("Only an unfinished active game can exit");
        }
        Instant at = persistedTime(now);
        for (Instant previous : new Instant[]{createdAt, presentedAt, answerStartedAt, lastAnsweredAt}) {
            if (previous != null && at.isBefore(previous)) {
                throw new IllegalArgumentException("Exit cannot precede saved game history");
            }
        }
        if (exitResult == GameSessionResult.ABANDONED) score = guaranteedScore;
        result = exitResult;
        finishedAt = at;
        activePlayerId = null;
        phase = GameSessionPhase.FINISHED;
    }

    private Instant persistedTime(Instant value) {
        return Objects.requireNonNull(value).truncatedTo(ChronoUnit.MICROS);
    }
}

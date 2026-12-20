package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

/** Frozen source-option labels. Caller selects once using the saved answer key under the owned game lock. */
@Entity
@Immutable
@Table(name = "game_fifty_fifty_uses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameFiftyFiftyUse {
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
    @Column(name = "eliminated_option_one", nullable = false, length = 1, updatable = false)
    private String eliminatedOptionOne;
    @Column(name = "eliminated_option_two", nullable = false, length = 1, updatable = false)
    private String eliminatedOptionTwo;
    @Column(name = "used_at", nullable = false, updatable = false)
    private Instant usedAt;

    // Service validates eligibility, correct-option exclusion and time; DB binds this snapshot to the saved question.
    public GameFiftyFiftyUse(GameSession game, UUID questionVersionId, List<String> eliminatedOptions, Instant now) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null) {
            throw new IllegalStateException("Only an active question can use 50:50");
        }
        var options = List.copyOf(eliminatedOptions);
        if (options.size() != 2) throw new IllegalArgumentException("50:50 requires two eliminated options");
        id = UuidCreator.getTimeOrderedEpoch(now);
        sessionId = game.getId();
        questionNumber = game.getCurrentQuestionNumber();
        this.questionVersionId = Objects.requireNonNull(questionVersionId);
        timerEnabled = game.isTimerEnabled();
        eliminatedOptionOne = options.getFirst();
        eliminatedOptionTwo = options.get(1);
        usedAt = now.truncatedTo(ChronoUnit.MICROS);
    }
}

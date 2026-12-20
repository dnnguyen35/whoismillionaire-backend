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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Original poll and elimination snapshot; never replace these with a later projected display. */
@Entity
@Immutable
@Table(name = "game_audience_uses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameAudienceUse {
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
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "correct_option", nullable = false, length = 1, columnDefinition = "char(1)", updatable = false)
    private String correctOption;
    @Column(name = "percentage_a", nullable = false, updatable = false)
    private int percentageA;
    @Column(name = "percentage_b", nullable = false, updatable = false)
    private int percentageB;
    @Column(name = "percentage_c", nullable = false, updatable = false)
    private int percentageC;
    @Column(name = "percentage_d", nullable = false, updatable = false)
    private int percentageD;
    @Column(name = "fifty_fifty_id", updatable = false)
    private UUID fiftyFiftyId;
    @Column(name = "eliminated_option_one", length = 1, updatable = false)
    private String eliminatedOptionOne;
    @Column(name = "eliminated_option_two", length = 1, updatable = false)
    private String eliminatedOptionTwo;
    @Column(name = "used_at", nullable = false, updatable = false)
    private Instant usedAt;

    // Service supplies the frozen key, generated poll and server Clock time under the owned session lock.
    public GameAudienceUse(GameSession game, UUID questionVersionId, String correctOption,
            Map<String, Integer> percentages, GameFiftyFiftyUse fiftyFifty, Instant now) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null) {
            throw new IllegalStateException("Only an active question can ask the audience");
        }
        var poll = Map.copyOf(percentages);
        if (poll.size() != 4 || !poll.keySet().containsAll(List.of("A", "B", "C", "D"))) {
            throw new IllegalArgumentException("Audience poll requires all four option labels");
        }
        id = UuidCreator.getTimeOrderedEpoch(now);
        sessionId = game.getId();
        questionNumber = game.getCurrentQuestionNumber();
        this.questionVersionId = Objects.requireNonNull(questionVersionId);
        this.correctOption = Objects.requireNonNull(correctOption);
        timerEnabled = game.isTimerEnabled();
        percentageA = poll.get("A");
        percentageB = poll.get("B");
        percentageC = poll.get("C");
        percentageD = poll.get("D");
        usedAt = now.truncatedTo(ChronoUnit.MICROS);
        if (fiftyFifty != null) {
            if (!sessionId.equals(fiftyFifty.getSessionId()) || questionNumber != fiftyFifty.getQuestionNumber()
                    || !questionVersionId.equals(fiftyFifty.getQuestionVersionId())
                    || timerEnabled != fiftyFifty.isTimerEnabled() || usedAt.isBefore(fiftyFifty.getUsedAt())) {
                throw new IllegalArgumentException("Captured 50:50 must belong to this question and precede audience use");
            }
            fiftyFiftyId = fiftyFifty.getId();
            eliminatedOptionOne = fiftyFifty.getEliminatedOptionOne();
            eliminatedOptionTwo = fiftyFifty.getEliminatedOptionTwo();
        }
    }
}

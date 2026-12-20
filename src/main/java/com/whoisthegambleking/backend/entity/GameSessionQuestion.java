package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Scalar IDs retain immutable content identity without hydrating question answers. */
@Entity
@Immutable
@Table(name = "game_session_questions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameSessionQuestion {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "session_id", nullable = false, updatable = false)
    private GameSession session;
    @Column(name = "question_number", nullable = false, updatable = false)
    private int questionNumber;
    @Column(name = "question_id", nullable = false, updatable = false)
    private long questionId;
    @Column(name = "question_version_id", nullable = false, updatable = false)
    private UUID questionVersionId;

    GameSessionQuestion(GameSession session, int questionNumber, long questionId, UUID questionVersionId, Instant now) {
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.session = Objects.requireNonNull(session);
        this.questionNumber = questionNumber;
        this.questionId = questionId;
        this.questionVersionId = Objects.requireNonNull(questionVersionId);
    }
}

package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameAnswer;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

/** Immutable answers use the caller's owned session write lock, never a second lock order. */
@Repository
public class GameAnswerRepository {
    private final EntityManager entities;

    public GameAnswerRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GameAnswer answer) { entities.persist(answer); }

    public Optional<GameAnswer> findBySessionIdAndQuestionNumberAndPlayerId(UUID sessionId, int number, UUID playerId) {
        return entities.createQuery("""
                select a from GameAnswer a join GameSession s on s.id = a.sessionId
                where a.sessionId = :session and a.questionNumber = :number and s.player.id = :player
                """, GameAnswer.class).setParameter("session", sessionId).setParameter("number", number)
                .setParameter("player", playerId).getResultList().stream().findFirst();
    }

    public Optional<GameAnswer> findByIdAndPlayerId(UUID answerId, UUID playerId) {
        return entities.createQuery("""
                select a from GameAnswer a join GameSession s on s.id = a.sessionId
                where a.id = :answer and s.player.id = :player
                """, GameAnswer.class).setParameter("answer", answerId).setParameter("player", playerId)
                .getResultList().stream().findFirst();
    }
}

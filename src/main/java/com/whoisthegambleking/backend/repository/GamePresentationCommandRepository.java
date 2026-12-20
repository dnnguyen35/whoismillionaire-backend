package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Caller authorizes and locks the owned game before reading or inserting receipts. */
@Repository
public class GamePresentationCommandRepository {
    private final EntityManager entities;

    public GamePresentationCommandRepository(EntityManager entities) { this.entities = entities; }

    public Optional<GamePresentationCommand> findBySessionIdAndRequestId(UUID sessionId, UUID requestId) {
        return entities.createQuery("""
                select c from GamePresentationCommand c where c.sessionId = :session and c.requestId = :request
                """, GamePresentationCommand.class).setParameter("session", sessionId)
                .setParameter("request", requestId).getResultList().stream().findFirst();
    }

    public void insert(GamePresentationCommand command) { entities.persist(command); }

    /** Caller holds the owned session lock; replay is checked before this new-command time guard. */
    public Optional<Instant> findLatestRecordedAtBySessionId(UUID sessionId) {
        return Optional.ofNullable(entities.createQuery("""
                select max(c.recordedAt) from GamePresentationCommand c where c.sessionId = :session
                """, Instant.class).setParameter("session", sessionId).getSingleResult());
    }

    public Optional<GamePresentationCommand> findPhoneFriendBySessionId(UUID sessionId) {
        return entities.createQuery("""
                select c from GamePresentationCommand c where c.sessionId = :session and c.action = :action
                """, GamePresentationCommand.class).setParameter("session", sessionId)
                .setParameter("action", GamePresentationAction.PHONE_A_FRIEND).getResultList().stream().findFirst();
    }
    public Optional<GamePresentationCommand> findExpertPanelBySessionId(UUID sessionId) {
        return entities.createQuery("""
                select c from GamePresentationCommand c where c.sessionId = :session and c.action = :action
                """, GamePresentationCommand.class).setParameter("session", sessionId)
                .setParameter("action", GamePresentationAction.ASK_EXPERTS).getResultList().stream().findFirst();
    }
}

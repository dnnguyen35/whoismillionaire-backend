package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

/** Caller authorizes and holds the existing player-first session lock before reading or inserting. */
@Repository
public class GameFiftyFiftyUseRepository {
    private final EntityManager entities;

    public GameFiftyFiftyUseRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GameFiftyFiftyUse use) { entities.persist(use); }

    public Optional<GameFiftyFiftyUse> findBySessionIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select u from GameFiftyFiftyUse u join GameSession s on s.id = u.sessionId
                where u.sessionId = :session and s.player.id = :player
                """, GameFiftyFiftyUse.class).setParameter("session", sessionId)
                .setParameter("player", playerId).getResultList().stream().findFirst();
    }
}

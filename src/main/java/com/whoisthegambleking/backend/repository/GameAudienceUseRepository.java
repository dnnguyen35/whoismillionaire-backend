package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameAudienceUse;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

/** Caller authorizes and holds the existing player-first session lock before accessing original polls. */
@Repository
public class GameAudienceUseRepository {
    private final EntityManager entities;

    public GameAudienceUseRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GameAudienceUse use) { entities.persist(use); }

    public Optional<GameAudienceUse> findBySessionIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select u from GameAudienceUse u join GameSession s on s.id = u.sessionId
                where u.sessionId = :session and s.player.id = :player
                """, GameAudienceUse.class).setParameter("session", sessionId)
                .setParameter("player", playerId).getResultList().stream().findFirst();
    }
}

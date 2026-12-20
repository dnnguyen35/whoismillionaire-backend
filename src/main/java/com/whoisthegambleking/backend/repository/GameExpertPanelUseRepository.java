package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameExpertPanelUse;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

/** Caller authorizes and holds the player-first session lock before reading accepted panels. */
@Repository
public class GameExpertPanelUseRepository {
    private final EntityManager entities;

    public GameExpertPanelUseRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GameExpertPanelUse use) { entities.persist(use); }

    public Optional<GameExpertPanelUse> findBySessionIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select u from GameExpertPanelUse u join GameSession s on s.id = u.sessionId
                where u.sessionId = :session and s.player.id = :player
                """, GameExpertPanelUse.class).setParameter("session", sessionId)
                .setParameter("player", playerId).getResultList().stream().findFirst();
    }
}

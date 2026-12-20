package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GamePhoneFriendUse;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

/** Caller authorizes and holds the player-first session lock before reading accepted suggestions. */
@Repository
public class GamePhoneFriendUseRepository {
    private final EntityManager entities;

    public GamePhoneFriendUseRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GamePhoneFriendUse use) { entities.persist(use); }

    public Optional<GamePhoneFriendUse> findBySessionIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select u from GamePhoneFriendUse u join GameSession s on s.id = u.sessionId
                where u.sessionId = :session and s.player.id = :player
                """, GamePhoneFriendUse.class).setParameter("session", sessionId)
                .setParameter("player", playerId).getResultList().stream().findFirst();
    }
}

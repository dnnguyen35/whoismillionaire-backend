package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.enums.GameMode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class GameRuleActivationRepository {
    private static final Map<String, Object> LOCK_HINTS = Map.of("jakarta.persistence.lock.timeout", 2000);
    private final EntityManager entities;

    public GameRuleActivationRepository(EntityManager entities) { this.entities = entities; }

    public Optional<GameRuleActivation> findByMode(GameMode mode) {
        return Optional.ofNullable(entities.find(GameRuleActivation.class, mode));
    }

    /** Fresh scalar default selection, including when an older activation is already managed. */
    public Optional<UUID> findCurrentRuleSetId(GameMode mode) {
        return entities.createQuery("""
                select a.ruleSet.id from GameRuleActivation a
                where a.mode = :mode and a.ruleSet is not null
                """, UUID.class).setParameter("mode", mode).getResultList().stream().findFirst();
    }

    // Caller owns the transaction. Refresh under lock, including previously loaded state.
    public Optional<GameRuleActivation> lockCurrent(GameMode mode) {
        var activation = entities.find(GameRuleActivation.class, mode);
        if (activation != null) entities.refresh(activation, LockModeType.PESSIMISTIC_WRITE, LOCK_HINTS);
        return Optional.ofNullable(activation);
    }

    public void flush() { entities.flush(); }
}

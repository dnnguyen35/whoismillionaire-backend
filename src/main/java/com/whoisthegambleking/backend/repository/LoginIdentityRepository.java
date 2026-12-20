package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class LoginIdentityRepository {
    private static final Map<String, Object> LOCK_HINTS = Map.of("jakarta.persistence.lock.timeout", 2000);
    private final EntityManager entityManager;

    public LoginIdentityRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public Optional<UUID> findPlayerIdByEmail(String email) {
        // Scalar discovery does not preload an unlocked Account into the persistence context.
        return entityManager.createQuery("select p.id from Player p join p.account a where a.email = :email", UUID.class)
                .setParameter("email", email).getResultList().stream().findFirst();
    }

    public Optional<UUID> findPlayerIdByAccountId(UUID accountId) {
        return entityManager.createQuery("select p.id from Player p where p.account.id = :account", UUID.class)
                .setParameter("account", accountId).getResultList().stream().findFirst();
    }

    public Optional<Player> lockCurrentPlayer(UUID playerId) {
        return lockCurrent(Player.class, playerId);
    }

    public Optional<Account> lockCurrentAccount(UUID accountId) {
        return lockCurrent(Account.class, accountId);
    }

    private <T> Optional<T> lockCurrent(Class<T> type, UUID id) {
        T entity = entityManager.find(type, id);
        if (entity != null) {
            // Refresh acquires the write lock while loading the current version.
            // Locking first can reject an already-managed stale version before refresh.
            entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE, LOCK_HINTS);
        }
        return Optional.ofNullable(entity);
    }
}

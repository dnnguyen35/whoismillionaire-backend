package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.PrincipalType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Tuple;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class RefreshTokenRepository {
    private static final Map<String, Object> LOCK_HINTS = Map.of("jakarta.persistence.lock.timeout", 2000);
    private final EntityManager entityManager;

    public RefreshTokenRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public RefreshToken saveAndFlush(RefreshToken token) {
        // New credentials only; usedAt changes on locked managed tokens use dirty checking.
        entityManager.persist(token);
        entityManager.flush();
        return token;
    }

    public Optional<Identity> findIdentityByHash(String credentialHash) {
        return entityManager.createQuery("""
                select t.id, f.id, p.id, a.id from RefreshToken t
                join t.family f join f.player p left join p.account a
                where t.credentialHash = :hash
                """, Tuple.class).setParameter("hash", credentialHash).getResultList().stream().findFirst()
                .map(row -> new Identity(row.get(0, UUID.class), row.get(1, UUID.class),
                        row.get(2, UUID.class), row.get(3, UUID.class)));
    }

    public boolean hasTokensForFamily(UUID familyId) {
        return !entityManager.createQuery("select t.id from RefreshToken t where t.family.id = :familyId", UUID.class)
                .setParameter("familyId", familyId).setMaxResults(1).getResultList().isEmpty();
    }

    public List<UUID> findFamilyIds(UUID playerId) {
        return entityManager.createQuery("select f.id from AuthSession f where f.player.id = :player order by f.id", UUID.class)
                .setParameter("player", playerId).getResultList();
    }

    // Caller holds the player's current write lock before discovery/ordered family locks.
    public List<UUID> findGuestFamilyIds(UUID playerId) {
        return entityManager.createQuery("""
                select f.id from AuthSession f where f.player.id = :player
                and f.principalType = :kind order by f.id
                """, UUID.class).setParameter("player", playerId)
                .setParameter("kind", PrincipalType.GUEST).getResultList();
    }

    // Internal callers hold fresh player/account locks first, then family, then token.
    // These lookups preserve used/revoked rows for reuse detection; eligibility is a service rule.
    public Optional<AuthSession> lockCurrentFamily(UUID familyId, UUID playerId) {
        return lockCurrent(AuthSession.class, familyId)
                .filter(family -> family.getPlayer().getId().equals(playerId));
    }

    public Optional<RefreshToken> lockCurrentToken(UUID tokenId, UUID familyId) {
        return lockCurrent(RefreshToken.class, tokenId)
                .filter(token -> token.getFamily().getId().equals(familyId));
    }

    private <T> Optional<T> lockCurrent(Class<T> type, UUID id) {
        T entity = entityManager.find(type, id);
        if (entity != null) {
            // Refresh acquires the lock while reading current state, including managed entities.
            entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE, LOCK_HINTS);
        }
        return Optional.ofNullable(entity);
    }

    public record Identity(UUID tokenId, UUID familyId, UUID playerId, UUID accountId) {}
}

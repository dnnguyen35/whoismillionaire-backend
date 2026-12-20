package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.PasswordMailOutbox;
import com.whoisthegambleking.backend.entity.PasswordResetToken;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PasswordRecoveryRepository {
    private final EntityManager entities;
    public PasswordRecoveryRepository(EntityManager entities) { this.entities = entities; }

    public void save(PasswordResetToken token, PasswordMailOutbox mail) {
        entities.persist(token);
        entities.persist(mail);
    }

    public Optional<PasswordResetToken> lockToken(UUID id) { return lock(PasswordResetToken.class, id); }
    public Optional<PasswordMailOutbox> lockMail(UUID id) { return lock(PasswordMailOutbox.class, id); }

    public Optional<Identity> findIdentity(String hash) {
        return entities.createQuery("""
                select t.id, a.id, p.id from PasswordResetToken t join t.account a join Player p on p.account.id=a.id
                where t.credentialHash=:hash
                """, jakarta.persistence.Tuple.class).setParameter("hash", hash).getResultList().stream().findFirst()
                .map(t -> new Identity(t.get(0, UUID.class), t.get(1, UUID.class), t.get(2, UUID.class)));
    }

    public java.util.List<UUID> findUnusedIds(UUID accountId) {
        return entities.createQuery("select t.id from PasswordResetToken t where t.account.id=:account and t.consumedAt is null order by t.id", UUID.class)
                .setParameter("account", accountId).getResultList();
    }

    public java.util.List<UUID> findDueMailIds(java.time.Instant now) {
        return entities.createQuery("""
                select m.id from PasswordMailOutbox m join m.resetToken t join t.account a
                where m.deliveredAt is null and m.attempts < 5 and m.nextAttemptAt <= :now
                and t.consumedAt is null and t.expiresAt > :now and a.status = :active
                order by m.nextAttemptAt, m.id
                """, UUID.class).setParameter("now", now)
                .setParameter("active", com.whoisthegambleking.backend.enums.AccountStatus.ACTIVE).setMaxResults(20).getResultList();
    }

    public record Identity(UUID tokenId, UUID accountId, UUID playerId) {}

    private <T> Optional<T> lock(Class<T> type, UUID id) {
        var entity = entities.find(type, id);
        if (entity != null) entities.refresh(entity, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(entity);
    }
}

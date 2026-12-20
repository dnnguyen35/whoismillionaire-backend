package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller owns the transaction and authorizes before replay. Locks refresh managed state. */
@Repository
public class AudioUploadTicketRepository {
    private final EntityManager entities;

    public AudioUploadTicketRepository(EntityManager entities) { this.entities = entities; }

    public AudioUploadTicket saveAndFlush(AudioUploadTicket ticket) {
        entities.persist(ticket);
        entities.flush();
        return ticket;
    }

    public void flush() { entities.flush(); }

    public Optional<AudioUploadTicket> findById(UUID id) {
        return Optional.ofNullable(entities.find(AudioUploadTicket.class, id));
    }

    public Optional<AudioUploadTicket> findByUploaderAndRequestId(UUID uploaderId, UUID requestId) {
        return entities.createQuery("""
                select t from AudioUploadTicket t
                where t.uploadedByAccount.id = :uploader and t.requestId = :request
                """, AudioUploadTicket.class).setParameter("uploader", uploaderId)
                .setParameter("request", requestId).getResultStream().findFirst();
    }

    public Optional<AudioUploadTicket> lockCurrent(UUID id) {
        var ticket = entities.find(AudioUploadTicket.class, id);
        if (ticket != null) entities.refresh(ticket, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(ticket);
    }

    // Bounded candidates only; future cleanup rechecks state/ownership under lock before any remote deletion.
    public List<AudioUploadTicket> findExpiredPending(Instant now, int limit) {
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Invalid upload expiry batch size");
        return entities.createQuery("""
                select t from AudioUploadTicket t where t.status = :status and t.expiresAt <= :now
                order by t.expiresAt, t.id
                """, AudioUploadTicket.class).setParameter("status", AudioUploadTicketStatus.PENDING)
                .setParameter("now", now).setMaxResults(limit).getResultList();
    }
}

package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller locks the exact advisor response first, including when its selection row is absent. */
@Repository
public class AudioPublicationRepository {
    private final EntityManager entities;

    public AudioPublicationRepository(EntityManager entities) { this.entities = entities; }

    public AudioPublication saveAndFlush(AudioPublication publication) {
        entities.persist(publication);
        entities.flush();
        return publication;
    }

    public Optional<AudioPublication> findByResponseId(UUID id) {
        return Optional.ofNullable(entities.find(AudioPublication.class, id));
    }

    public Optional<AudioPublication> lockCurrent(UUID id) {
        var publication = entities.find(AudioPublication.class, id);
        if (publication != null) entities.refresh(publication, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(publication);
    }

    // Exact selected identity only; never substitute another response/version or historical approval.
    public Optional<AudioAsset> findEligibleAsset(UUID responseId, String endpoint, String bucket, Instant now) {
        return entities.createQuery("""
                select a from AudioPublication p join p.asset a join p.advisorResponse r join r.advisor advisor
                join AudioAssetLocation location on location.id = a.id
                where p.id = :response and a.status = :audioStatus and r.status = :contentStatus
                  and advisor.enabled = true and location.provider = 'R2'
                  and location.endpoint = :endpoint and location.bucket = :bucket
                  and p.updatedAt <= :now and a.approvedAt <= :now and r.approvedAt <= :now
                  and advisor.updatedAt <= :now
                """, AudioAsset.class).setParameter("response",responseId)
                .setParameter("audioStatus",AudioAssetStatus.APPROVED).setParameter("contentStatus",AdvisorResponseStatus.APPROVED)
                .setParameter("endpoint",endpoint).setParameter("bucket",bucket).setParameter("now",now)
                .getResultStream().findFirst();
    }

    public void flush() { entities.flush(); }
}

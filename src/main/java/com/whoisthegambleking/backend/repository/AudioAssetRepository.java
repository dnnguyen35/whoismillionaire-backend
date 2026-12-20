package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller owns the transaction. Accepted content is inserted once; metadata locks refresh current state. */
@Repository
public class AudioAssetRepository {
    private final EntityManager entities;

    public AudioAssetRepository(EntityManager entities) { this.entities = entities; }

    public AudioAsset saveAndFlush(AudioAsset asset) {
        entities.persist(asset);
        entities.flush();
        return asset;
    }

    public Optional<AudioAsset> findById(UUID id) {
        return Optional.ofNullable(entities.find(AudioAsset.class, id));
    }

    public Optional<AudioAsset> lockCurrent(UUID id) {
        var asset = entities.find(AudioAsset.class, id);
        if (asset != null) entities.refresh(asset, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(asset);
    }

    public Page<AudioAsset> findReviewPage(AudioAssetStatus status, UUID responseId, int page, int size) {
        var pageable=PageRequest.of(page,size);
        String responseFilter=responseId==null ? "" : " and a.advisorResponse.id = :response";
        var query=entities.createQuery("select a from AudioAsset a where a.status = :status"+responseFilter+
                " order by a.createdAt desc,a.id desc",AudioAsset.class).setParameter("status",status);
        var count=entities.createQuery("select count(a) from AudioAsset a where a.status = :status"+responseFilter,Long.class)
                .setParameter("status",status);
        if (responseId!=null) { query.setParameter("response",responseId); count.setParameter("response",responseId); }
        return new PageImpl<>(query.setFirstResult(Math.toIntExact(pageable.getOffset())).setMaxResults(size).getResultList(),pageable,count.getSingleResult());
    }

    public Page<AudioAsset> findPage(UUID responseId, int page, int size) {
        var pageable = PageRequest.of(page, size);
        var content = entities.createQuery("""
                select a from AudioAsset a where a.advisorResponse.id = :response
                order by a.createdAt desc, a.id desc
                """, AudioAsset.class).setParameter("response", responseId)
                .setFirstResult(Math.toIntExact(pageable.getOffset())).setMaxResults(size).getResultList();
        long total = entities.createQuery("select count(a) from AudioAsset a where a.advisorResponse.id = :response", Long.class)
                .setParameter("response", responseId).getSingleResult();
        return new PageImpl<>(content, pageable, total);
    }
}

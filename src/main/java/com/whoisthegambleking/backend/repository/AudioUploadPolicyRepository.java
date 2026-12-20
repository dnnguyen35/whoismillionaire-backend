package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;

/** Caller owns the transaction. A missing singleton is not created or protected by a row lock. */
@Repository
public class AudioUploadPolicyRepository {
    private final EntityManager entities;

    public AudioUploadPolicyRepository(EntityManager entities) { this.entities = entities; }

    public AudioUploadPolicy saveAndFlush(AudioUploadPolicy policy) {
        entities.persist(policy);
        entities.flush();
        return policy;
    }

    public void flush() { entities.flush(); }

    public Optional<AudioUploadPolicy> findCurrent() {
        return entities.createQuery("select p from AudioUploadPolicy p where p.policyKey = :key", AudioUploadPolicy.class)
                .setParameter("key", AudioUploadPolicy.POLICY_KEY).getResultStream().findFirst();
    }

    public Optional<AudioUploadPolicy> lockCurrent() {
        var policy = findCurrent();
        policy.ifPresent(value -> entities.refresh(value, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000)));
        return policy;
    }
}

package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Advisor;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller owns the transaction; updates refresh under lock before checking revision. */
@Repository
public class AdvisorRepository {
    private final EntityManager entities;

    public AdvisorRepository(EntityManager entities) { this.entities = entities; }

    public Advisor saveAndFlush(Advisor advisor) {
        entities.persist(advisor);
        entities.flush();
        return advisor;
    }

    public Optional<Advisor> findById(UUID id) { return Optional.ofNullable(entities.find(Advisor.class, id)); }

    public Optional<Advisor> lockCurrent(UUID id) {
        var advisor = entities.find(Advisor.class, id);
        if (advisor != null) entities.refresh(advisor, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(advisor);
    }

    public Page<Advisor> findPage(int page, int size) {
        var content = entities.createQuery("select a from Advisor a order by a.createdAt desc, a.id desc", Advisor.class)
                .setFirstResult(page * size).setMaxResults(size).getResultList();
        long count = entities.createQuery("select count(a) from Advisor a", Long.class).getSingleResult();
        return new PageImpl<>(content, PageRequest.of(page, size), count);
    }

    public void flush() { entities.flush(); }
}

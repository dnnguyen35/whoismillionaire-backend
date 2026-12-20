package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller owns the transaction. Content is inserted once; review refreshes under lock. */
@Repository
public class AdvisorResponseRepository {
    private final EntityManager entities;

    public AdvisorResponseRepository(EntityManager entities) { this.entities = entities; }

    public AdvisorResponse saveAndFlush(AdvisorResponse response) {
        entities.persist(response);
        entities.flush();
        return response;
    }

    public Optional<AdvisorResponse> findById(UUID id) {
        return Optional.ofNullable(entities.find(AdvisorResponse.class, id));
    }

    public Optional<AdvisorResponse> lockCurrent(UUID id) {
        var response = entities.find(AdvisorResponse.class, id);
        if (response != null) entities.refresh(response, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(response);
    }

    public Page<AdvisorResponse> findPage(UUID advisorId, int page, int size) {
        var content = entities.createQuery("""
                select r from AdvisorResponse r where r.advisor.id = :advisor
                order by r.createdAt desc, r.id desc
                """, AdvisorResponse.class).setParameter("advisor", advisorId)
                .setFirstResult(page * size).setMaxResults(size).getResultList();
        long total = entities.createQuery("select count(r) from AdvisorResponse r where r.advisor.id = :advisor", Long.class)
                .setParameter("advisor", advisorId).getSingleResult();
        return new PageImpl<>(content, PageRequest.of(page, size), total);
    }

    // Callers supply a bounded page. Never substitute the current version or correct option.
    public List<AdvisorResponse> findEligible(UUID versionId, AdvisorResponseRole role, String option, Pageable page) {
        return entities.createQuery("""
                select r from AdvisorResponse r join r.advisor a
                where r.questionVersion.id = :version and r.role = :role
                  and r.suggestedOption = :option and r.status = :status and a.enabled = true
                order by r.id
                """, AdvisorResponse.class).setParameter("version", versionId).setParameter("role", role)
                .setParameter("option", option).setParameter("status", AdvisorResponseStatus.APPROVED)
                .setFirstResult(Math.toIntExact(page.getOffset())).setMaxResults(page.getPageSize()).getResultList();
    }

    /** At most three distinct advisors suffice to assign three panel positions.
     * Select one stable, currently eligible response per advisor before applying the bound. */
    public List<AdvisorResponse> findExpertPanelCandidates(UUID versionId, String option, Instant now) {
        return entities.createQuery("""
                select r from AdvisorResponse r join r.advisor a
                where r.questionVersion.id = :version and r.role = :role
                  and r.suggestedOption = :option and r.status = :status and a.enabled = true
                  and r.approvedAt <= :now and r.updatedAt <= :now and a.updatedAt <= :now
                  and not exists (select other.id from AdvisorResponse other
                      where other.advisor.id = a.id and other.questionVersion.id = :version
                        and other.role = :role and other.suggestedOption = :option and other.status = :status
                        and other.approvedAt <= :now and other.updatedAt <= :now and other.id < r.id)
                order by a.id, r.id
                """, AdvisorResponse.class).setParameter("version", versionId)
                .setParameter("role", AdvisorResponseRole.ASK_EXPERTS).setParameter("option", option)
                .setParameter("status", AdvisorResponseStatus.APPROVED).setParameter("now", now)
                .setMaxResults(3).getResultList();
    }

    public long count() { return entities.createQuery("select count(r) from AdvisorResponse r", Long.class).getSingleResult(); }
    public void flush() { entities.flush(); }
}

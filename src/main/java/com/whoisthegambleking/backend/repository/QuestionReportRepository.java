package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.repository.projection.QuestionReportEncounter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller authorizes and owns the transaction; submission locks player/family/game first. */
@Repository
public class QuestionReportRepository {
    private final EntityManager entities;

    public QuestionReportRepository(EntityManager entities) { this.entities = entities; }

    public void insert(QuestionReport report) { entities.persist(report); }

    public Optional<QuestionReport> findByIdAndPlayerId(UUID id, UUID playerId) {
        return entities.createQuery("select r from QuestionReport r where r.id = :id and r.playerId = :player", QuestionReport.class)
                .setParameter("id", id).setParameter("player", playerId).getResultList().stream().findFirst();
    }

    public Optional<QuestionReport> findByPlayerIdAndRequestId(UUID playerId, UUID requestId) {
        return entities.createQuery("select r from QuestionReport r where r.playerId = :player and r.requestId = :request", QuestionReport.class)
                .setParameter("player", playerId).setParameter("request", requestId).getResultList().stream().findFirst();
    }

    public Optional<QuestionReport> findByPlayerIdAndQuestionVersionId(UUID playerId, UUID versionId) {
        return entities.createQuery("select r from QuestionReport r where r.playerId = :player and r.questionVersionId = :version", QuestionReport.class)
                .setParameter("player", playerId).setParameter("version", versionId).getResultList().stream().findFirst();
    }

    public Optional<QuestionReportEncounter> findEncounter(UUID sessionId, int number, UUID playerId) {
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.QuestionReportEncounter(c.id, q.questionVersionId)
                from GameSessionQuestion q join q.session s
                join GamePresentationCommand c on c.sessionId = s.id and c.questionNumber = q.questionNumber
                where s.id = :session and s.player.id = :player and q.questionNumber = :number and c.action = :action
                order by c.recordedAt, c.id
                """, QuestionReportEncounter.class).setParameter("session", sessionId).setParameter("player", playerId)
                .setParameter("number", number).setParameter("action", GamePresentationAction.OPEN_QUESTION)
                .setMaxResults(1).getResultList().stream().findFirst();
    }

    /** Fresh read without a report write lock; submission identity is immutable. */
    public Optional<QuestionReport> findCurrentByIdAndPlayerId(UUID id, UUID playerId) {
        var report = findByIdAndPlayerId(id, playerId);
        report.ifPresent(entities::refresh);
        return report;
    }

    /** Current ADMIN authorization is the caller's responsibility. */
    public Optional<QuestionReport> findCurrentById(UUID id) {
        var report = entities.find(QuestionReport.class, id);
        if (report != null) entities.refresh(report);
        return Optional.ofNullable(report);
    }

    /** ADMIN service must authorize before this internal lookup. Refresh also replaces preloaded state. */
    public Optional<QuestionReport> lockCurrent(UUID id) {
        var report = entities.find(QuestionReport.class, id);
        if (report != null) entities.refresh(report, LockModeType.PESSIMISTIC_WRITE,
                Map.of("jakarta.persistence.lock.timeout", 2000));
        return Optional.ofNullable(report);
    }

    public void flush() { entities.flush(); }
}

package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Tuple;
import org.springframework.stereotype.Repository;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

@Repository
public class QuestionSelectionRepository {
    private static final Map<String, Object> LOCK_HINTS = Map.of("jakarta.persistence.lock.timeout", 2000);
    private static final String ACTIVE_METADATA = """
            select new com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate(
                q.id, v.id, v.tier, v.difficulty, v.subcategory.id, v.conceptKey)
            from QuestionVersion v join v.question q
            where q.status = :status and v.version = q.currentVersion
            """;
    private final EntityManager entities;

    public QuestionSelectionRepository(EntityManager entities) { this.entities = entities; }

    /** Caller supplies the planner's pool limit and rejects the extra overflow row. */
    public List<QuestionSelectionCandidate> findCurrentActiveCandidates(int candidateLimit) {
        if (candidateLimit < 1) throw new IllegalArgumentException("Candidate limit must be positive");
        return entities.createQuery(ACTIVE_METADATA + " order by q.id", QuestionSelectionCandidate.class)
                .setParameter("status", QuestionStatus.ACTIVE)
                .setMaxResults(Math.addExact(candidateLimit, 1)).getResultList();
    }

    /** Caller holds the creation transaction; compare returned metadata before persisting a game. */
    public List<QuestionSelectionCandidate> lockCurrentActiveCandidates(List<Long> questionIds) {
        var ids = List.copyOf(questionIds);
        if (ids.isEmpty() || ids.size() > 100) throw new IllegalArgumentException("Selected question count must be 1 to 100");
        var roots = entities.createQuery("select q.id, q.sourceId from Question q where q.id in :ids", Tuple.class)
                .setParameter("ids", ids).getResultList();
        // Java ordering matches QuestionImportService, independent of database collation/identity order.
        roots.sort(Comparator.comparing(row -> row.get(1, String.class)));
        for (var root : roots) {
            var question = entities.find(Question.class, root.get(0, Long.class));
            if (question != null) entities.refresh(question, LockModeType.PESSIMISTIC_WRITE, LOCK_HINTS);
        }
        return entities.createQuery(ACTIVE_METADATA + " and q.id in :ids order by q.id", QuestionSelectionCandidate.class)
                .setParameter("status", QuestionStatus.ACTIVE).setParameter("ids", ids).getResultList();
    }
}

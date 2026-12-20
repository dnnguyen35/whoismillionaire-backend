package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.GameMode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import com.whoisthegambleking.backend.repository.projection.GameLifecycleCandidate;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot;
import com.whoisthegambleking.backend.repository.projection.PlayerAchievementSnapshot;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Caller owns transactions and player-first creation locking; never exposed by HTTP. */
@Repository
public class GameSessionRepository {
    private static final Map<String, Object> LOCK_HINTS = Map.of("jakarta.persistence.lock.timeout", 2000);
    private final EntityManager entities;

    public GameSessionRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GameSession session) { entities.persist(session); }
    public void flush() { entities.flush(); }

    /** Unlocked scalar discovery; processing must acquire fresh player-first locks in its own transaction. */
    public List<GameLifecycleCandidate> findDueLifecycleCandidates(Instant cutoff, int limit) {
        if (cutoff == null || limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Lifecycle scan requires a cutoff and limit from 1 to 1000");
        }
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameLifecycleCandidate(
                    s.id, s.player.id,
                    case when s.phase = :presenting then s.presentationExpiresAt
                         when s.phase = :answering then s.expiresAt else s.inactivityExpiresAt end)
                from GameSession s
                where s.activePlayerId is not null
                    and ((s.phase = :presenting and s.presentationExpiresAt <= :cutoff)
                        or (s.phase = :answering and s.timerEnabled = true and s.expiresAt <= :cutoff)
                        or (s.phase = :between and s.inactivityExpiresAt <= :cutoff))
                order by case when s.phase = :presenting then s.presentationExpiresAt
                              when s.phase = :answering then s.expiresAt else s.inactivityExpiresAt end, s.id
                """, GameLifecycleCandidate.class)
                .setParameter("presenting", GameSessionPhase.PRESENTING)
                .setParameter("answering", GameSessionPhase.QUESTION_ACTIVE)
                .setParameter("between", GameSessionPhase.BETWEEN_QUESTIONS)
                .setParameter("cutoff", cutoff).setMaxResults(limit).getResultList();
    }

    public Optional<GameSession> findByIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("select s from GameSession s where s.id = :session and s.player.id = :player", GameSession.class)
                .setParameter("session", sessionId).setParameter("player", playerId).getResultList().stream().findFirst();
    }

    /** Caller authorizes before reading; the query also restricts ownership and terminal state. */
    public Optional<GameSessionResultSnapshot> findResultByIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot(
                    s.id, s.ruleSet.id, s.mode, s.timerEnabled, s.result, s.currentQuestionNumber,
                    s.score, s.guaranteedScore, s.createdAt, s.lastAnsweredAt, s.finishedAt)
                from GameSession s where s.id = :session and s.player.id = :player and s.phase = :finished
                """, GameSessionResultSnapshot.class).setParameter("session", sessionId).setParameter("player", playerId)
                .setParameter("finished", GameSessionPhase.FINISHED).getResultList().stream().findFirst();
    }

    /** Caller authorizes the owner and holds the transaction. Reads committed terminal metadata only. */
    public Page<GameSessionResultSnapshot> findHistoryByPlayerId(UUID playerId, Boolean timerEnabled,
            GameSessionResult result, int page, int size) {
        if (playerId == null || page < 0 || page > 10000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("History requires an owner, page 0 to 10000 and size 1 to 100");
        }
        String where = " where s.player.id = :player and s.mode = :mode and s.phase = :finished";
        if (timerEnabled != null) where += " and s.timerEnabled = :timed";
        if (result != null) where += " and s.result = :result";
        var contentQuery = entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot(
                    s.id, s.ruleSet.id, s.mode, s.timerEnabled, s.result, s.currentQuestionNumber,
                    s.score, s.guaranteedScore, s.createdAt, s.lastAnsweredAt, s.finishedAt)
                from GameSession s
                """ + where + " order by s.finishedAt desc, s.id desc", GameSessionResultSnapshot.class);
        var countQuery = entities.createQuery("select count(s) from GameSession s" + where, Long.class);
        for (var query : List.of(contentQuery, countQuery)) {
            query.setParameter("player", playerId).setParameter("mode", GameMode.CHALLENGE)
                    .setParameter("finished", GameSessionPhase.FINISHED);
            if (timerEnabled != null) query.setParameter("timed", timerEnabled);
            if (result != null) query.setParameter("result", result);
        }
        var content = contentQuery.setFirstResult(page * size).setMaxResults(size).getResultList();
        long total = countQuery.getSingleResult();
        return new PageImpl<>(content, PageRequest.of(page, size), total);
    }

    /** One aggregate query keeps timing totals and per-rule best scores on the same committed view. */
    public List<PlayerAchievementSnapshot> findAchievementsByPlayerId(UUID playerId) {
        if (playerId == null) throw new IllegalArgumentException("Achievements require an owner");
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.PlayerAchievementSnapshot(
                    s.ruleSet.id, s.ruleSet.questionCount, s.timerEnabled, count(s),
                    sum(case when s.result = :won then 1L else 0L end), max(s.score))
                from GameSession s
                where s.player.id = :player and s.mode = :mode and s.phase = :finished
                group by s.ruleSet.id, s.ruleSet.questionCount, s.timerEnabled
                order by s.timerEnabled desc, s.ruleSet.id
                """, PlayerAchievementSnapshot.class)
                .setParameter("player", playerId).setParameter("mode", GameMode.CHALLENGE)
                .setParameter("finished", GameSessionPhase.FINISHED).setParameter("won", GameSessionResult.WON)
                .getResultList();
    }

    public Optional<GameSession> findByCreateRequestIdAndPlayerId(UUID requestId, UUID playerId) {
        return entities.createQuery("select s from GameSession s where s.createRequestId = :request and s.player.id = :player", GameSession.class)
                .setParameter("request", requestId).setParameter("player", playerId).getResultList().stream().findFirst();
    }

    public Optional<GameSession> findActiveByPlayerId(UUID playerId) {
        return entities.createQuery("select s from GameSession s where s.activePlayerId = :player", GameSession.class)
                .setParameter("player", playerId).getResultList().stream().findFirst();
    }

    public Optional<GameCurrentQuestion> findCurrentQuestionByIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion(
                    q.questionNumber, q.questionVersionId, v.tier, v.difficulty, v.questionText,
                    v.optionA, v.optionB, v.optionC, v.optionD)
                from GameSession s join s.questions q
                join QuestionVersion v on v.id = q.questionVersionId and v.question.id = q.questionId
                where s.id = :session and s.player.id = :player
                    and q.questionNumber = s.currentQuestionNumber
                """, GameCurrentQuestion.class)
                .setParameter("session", sessionId).setParameter("player", playerId).getResultList().stream().findFirst();
    }

    public Optional<GameCurrentQuestion> findQuestionByNumberAndPlayerId(UUID sessionId, UUID playerId, int number) {
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion(
                    q.questionNumber, q.questionVersionId, v.tier, v.difficulty, v.questionText,
                    v.optionA, v.optionB, v.optionC, v.optionD)
                from GameSession s join s.questions q
                join QuestionVersion v on v.id = q.questionVersionId and v.question.id = q.questionId
                where s.id = :session and s.player.id = :player and q.questionNumber = :number
                """, GameCurrentQuestion.class).setParameter("session", sessionId).setParameter("player", playerId)
                .setParameter("number", number).getResultList().stream().findFirst();
    }

    /** Only the saved current version is evaluated; current catalog status/version cannot replace it. */
    public Optional<GameAnswerKey> findCurrentAnswerKeyByIdAndPlayerId(UUID sessionId, UUID playerId) {
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameAnswerKey(
                    q.questionNumber, q.questionVersionId, v.correctAnswer, v.explanation)
                from GameSession s join s.questions q
                join QuestionVersion v on v.id = q.questionVersionId and v.question.id = q.questionId
                where s.id = :session and s.player.id = :player and q.questionNumber = s.currentQuestionNumber
                """, GameAnswerKey.class).setParameter("session", sessionId).setParameter("player", playerId)
                .getResultList().stream().findFirst();
    }

    /** For replay, the caller first verifies an owned final answer/receipt for this question. */
    public Optional<GameAnswerKey> findAnswerKeyByNumberAndPlayerId(UUID sessionId, UUID playerId, int number) {
        return entities.createQuery("""
                select new com.whoisthegambleking.backend.repository.projection.GameAnswerKey(
                    q.questionNumber, q.questionVersionId, v.correctAnswer, v.explanation)
                from GameSession s join s.questions q
                join QuestionVersion v on v.id = q.questionVersionId and v.question.id = q.questionId
                where s.id = :session and s.player.id = :player and q.questionNumber = :number
                """, GameAnswerKey.class).setParameter("session", sessionId).setParameter("player", playerId)
                .setParameter("number", number).getResultList().stream().findFirst();
    }

    public Optional<GameSession> lockCurrentByIdAndPlayerId(UUID sessionId, UUID playerId) {
        var session = findByIdAndPlayerId(sessionId, playerId);
        session.ifPresent(value -> entities.refresh(value, LockModeType.PESSIMISTIC_WRITE, LOCK_HINTS));
        return session;
    }
}

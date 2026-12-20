package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.repository.GameSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.temporal.ChronoUnit;

@Service
public class GameLifecycleBatchService {
    private static final Logger log = LoggerFactory.getLogger(GameLifecycleBatchService.class);
    private final GameSessionRepository games;
    private final GameReconciliationService reconciliation;
    private final Clock clock;
    private final int batchSize;

    public GameLifecycleBatchService(GameSessionRepository games, GameReconciliationService reconciliation,
            Clock clock, @Value("${app.game-lifecycle.batch-size:100}") int batchSize) {
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("Game lifecycle batch size must be from 1 to 1000");
        }
        this.games = games;
        this.reconciliation = reconciliation;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    // No ambient transaction: each proxied reconciliation call commits or rolls back independently.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Result runBatch() {
        var candidates = games.findDueLifecycleCandidates(clock.instant().truncatedTo(ChronoUnit.MICROS), batchSize);
        int processed = 0;
        int failed = 0;
        for (var candidate : candidates) {
            try {
                reconciliation.reconcile(candidate.playerId(), candidate.sessionId());
                processed++;
            } catch (RuntimeException exception) {
                // Never log exception messages/causes that may contain answer-bearing persistence details.
                log.warn("Game lifecycle reconciliation deferred for session {}", candidate.sessionId());
                failed++;
            }
        }
        return new Result(candidates.size(), processed, failed);
    }

    /** Processed includes stale candidates that safely became no-ops under the current locks. */
    public record Result(int selected, int processed, int failed) {}
}

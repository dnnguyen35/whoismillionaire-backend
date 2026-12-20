package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.GameLifecycleBatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "app.game-lifecycle.enabled", havingValue = "true")
public class GameLifecycleScheduling {
    private static final Logger log = LoggerFactory.getLogger(GameLifecycleScheduling.class);
    private final GameLifecycleBatchService batches;

    public GameLifecycleScheduling(GameLifecycleBatchService batches) { this.batches = batches; }

    @Scheduled(fixedDelayString = "${app.game-lifecycle.poll-interval:1000}",
            initialDelayString = "${app.game-lifecycle.poll-interval:1000}")
    public void processDueSessions() {
        try { batches.runBatch(); }
        catch (RuntimeException exception) { log.warn("Game lifecycle candidate scan temporarily unavailable"); }
    }
}

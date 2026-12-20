package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.UUID;

/** Internal version creation; admin access and activation belong to F20. */
@Service
public class GameRuleVersionService {
    private final GameRuleValidationService validation;
    private final GameRuleRepository rules;
    private final Clock clock;

    public GameRuleVersionService(GameRuleValidationService validation, GameRuleRepository rules, Clock clock) {
        this.validation = validation;
        this.rules = rules;
        this.clock = clock;
    }

    @Transactional
    public UUID create(GameRuleRequest request) {
        validation.validate(request);
        var version = new GameRuleSet(request, clock.instant());
        rules.insert(version);
        return version.getId();
    }
}

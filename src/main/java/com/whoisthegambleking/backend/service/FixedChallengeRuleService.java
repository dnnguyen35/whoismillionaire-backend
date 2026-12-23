package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class FixedChallengeRuleService {
    public static final String SYSTEM_KEY = "CHALLENGE_CLASSIC_V1";
    public static final int EXPERT_PANEL_UNLOCK_QUESTION = 6;

    private final GameRuleRepository rules;
    private final GameRuleActivationRepository activations;
    private final GameRuleValidationService validation;
    private final Clock clock;

    public FixedChallengeRuleService(GameRuleRepository rules, GameRuleActivationRepository activations,
            GameRuleValidationService validation, Clock clock) {
        this.rules = rules;
        this.activations = activations;
        this.validation = validation;
        this.clock = clock;
    }

    /** Serialize startup provisioning through the existing mode row; old sessions keep their saved rule. */
    @Transactional
    public UUID initialize() {
        var activation = activations.lockCurrent(GameMode.CHALLENGE)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var fixed = rules.findBySystemKey(SYSTEM_KEY).orElseGet(() -> {
            var definition = definition();
            validation.validate(definition);
            var created = new GameRuleSet(definition, clock.instant(), SYSTEM_KEY);
            rules.insert(created);
            return created;
        });
        if (activation.getRuleSet() == null || !activation.getRuleSet().getId().equals(fixed.getId())) {
            activation.activate(fixed, clock.instant());
            activations.flush();
        }
        return fixed.getId();
    }

    private GameRuleRequest definition() {
        long[] scores = {200, 400, 600, 1000, 2000, 3000, 6000, 10000, 14000, 22000,
                30000, 40000, 60000, 85000, 150000};
        var levels = new ArrayList<GameRuleRequest.Level>();
        for (int index = 0; index < scores.length; index++) {
            int questionNumber = index + 1;
            levels.add(new GameRuleRequest.Level(scores[index], questionNumber == 5 || questionNumber == 10));
        }
        return new GameRuleRequest(List.of(new GameRuleRequest.Tier(5, 30), new GameRuleRequest.Tier(5, 45),
                new GameRuleRequest.Tier(5, 60)), levels, 10, 86400, true, true, false, 2);
    }
}

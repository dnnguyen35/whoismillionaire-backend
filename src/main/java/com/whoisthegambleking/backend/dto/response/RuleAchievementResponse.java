package com.whoisthegambleking.backend.dto.response;

import java.util.UUID;

public record RuleAchievementResponse(UUID ruleSetId, int questionCount, long completedCount,
        long winCount, long bestScore) {}

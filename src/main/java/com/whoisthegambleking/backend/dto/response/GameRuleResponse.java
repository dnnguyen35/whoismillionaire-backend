package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record GameRuleResponse(UUID ruleSetId, Instant createdAt, int questionCount,
                               int presentationSeconds, int inactivitySeconds,
                               boolean timedAllowed, boolean untimedAllowed, boolean defaultTimerEnabled,
                               List<Tier> tiers, List<Level> levels, int maxPerSubcategory) {
    public record Tier(int tier, int questionCount, int answerSeconds) {}
    public record Level(int questionNumber, long score, boolean guaranteed) {}
}

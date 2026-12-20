package com.whoisthegambleking.backend.dto.request;

import java.util.List;

/** Ordered levels define the question count; tier quotas apply in catalog tier order. */
public record GameRuleRequest(
        List<Tier> tiers,
        List<Level> levels,
        Integer presentationSeconds,
        Integer inactivitySeconds,
        Boolean timedAllowed,
        Boolean untimedAllowed,
        Boolean defaultTimerEnabled,
        Integer maxPerSubcategory) {

    public static final int DEFAULT_MAX_PER_SUBCATEGORY = 2;

    public GameRuleRequest {
        if (maxPerSubcategory == null) maxPerSubcategory = DEFAULT_MAX_PER_SUBCATEGORY;
    }

    public GameRuleRequest(List<Tier> tiers, List<Level> levels, Integer presentationSeconds, Integer inactivitySeconds,
                           Boolean timedAllowed, Boolean untimedAllowed, Boolean defaultTimerEnabled) {
        this(tiers, levels, presentationSeconds, inactivitySeconds, timedAllowed, untimedAllowed, defaultTimerEnabled,
                DEFAULT_MAX_PER_SUBCATEGORY);
    }

    public record Tier(Integer questionCount, Integer answerSeconds) {}

    /** Score is the total reached at this level, not an amount to add. */
    public record Level(Long score, Boolean guaranteed) {}
}

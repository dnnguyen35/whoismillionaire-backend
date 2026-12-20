package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.UUID;

public record GameRuleSummaryResponse(UUID ruleSetId, Instant createdAt, int questionCount,
                                      boolean timedAllowed, boolean untimedAllowed, boolean defaultTimerEnabled, int maxPerSubcategory) {}

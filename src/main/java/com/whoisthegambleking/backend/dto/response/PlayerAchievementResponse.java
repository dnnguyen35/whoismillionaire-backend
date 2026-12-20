package com.whoisthegambleking.backend.dto.response;

import java.util.List;

public record PlayerAchievementResponse(boolean timerEnabled, long completedCount, long winCount,
        List<RuleAchievementResponse> rules) {}

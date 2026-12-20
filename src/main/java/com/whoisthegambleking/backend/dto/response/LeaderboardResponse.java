package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import java.time.Instant;
import java.util.UUID;

public record LeaderboardResponse(GameMode mode, UUID ruleSetId, int questionCount, boolean timerEnabled,
        LeaderboardPeriod period, String timeZone, Instant periodStart, Instant periodEnd,
        PageResponse<LeaderboardEntryResponse> entries) {}

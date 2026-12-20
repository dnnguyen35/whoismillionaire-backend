package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import com.whoisthegambleking.backend.enums.GameMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Approved scalar statistics only; event totals are independent of session creation cohorts. */
public record AdminStatisticsResponse(GameMode mode, UUID ruleSetId, AdminStatisticsPeriod period,
        String timeZone, Instant periodStart, Instant periodEnd, Instant generatedAt, List<Timing> timings) {
    public record Timing(boolean timerEnabled, Sessions sessions, Answers answers, Lifelines lifelines, Reports reports) {}
    public record Sessions(long created, long finished, long won, long lost, long stopped, long abandoned, long inactivity) {}
    public record Answers(long total, long correct, long wrong, long timeout) {}
    public record Lifelines(long total, long fiftyFifty, long askAudience, long phoneAFriend, long askExperts) {}
    public record Reports(long created, long reviewed, long resolved, long dismissed) {}
}

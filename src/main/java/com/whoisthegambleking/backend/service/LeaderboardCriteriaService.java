package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.exception.AppException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import org.springframework.stereotype.Service;

/** Server-owned leaderboard calendar and bounded criteria; no persistence or HTTP behavior. */
@Service
public class LeaderboardCriteriaService {
    private static final ZoneId TIME_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private final Clock clock;

    public LeaderboardCriteriaService(Clock clock) { this.clock = clock; }

    public Criteria resolve(LeaderboardPeriod period, Boolean timerEnabled, Integer page, Integer size) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? 20 : size;
        if (resolvedPage < 0 || resolvedPage > 10000 || resolvedSize < 1 || resolvedSize > 100) {
            throw new AppException(ErrorCode.INVALID_FILTER, "Page must be 0 to 10000 and size 1 to 100");
        }
        var resolvedPeriod = period == null ? LeaderboardPeriod.ALL_TIME : period;
        boolean resolvedTiming = timerEnabled == null || timerEnabled;
        var now = clock.instant();
        LocalDate startDate = switch (resolvedPeriod) {
            case DAY -> now.atZone(TIME_ZONE).toLocalDate();
            case WEEK -> now.atZone(TIME_ZONE).toLocalDate()
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case ALL_TIME -> null;
        };
        Instant start = null;
        Instant end = null;
        if (startDate != null) {
            start = startDate.atStartOfDay(TIME_ZONE).toInstant();
            var endDate = resolvedPeriod == LeaderboardPeriod.WEEK ? startDate.plusWeeks(1) : startDate.plusDays(1);
            end = endDate.atStartOfDay(TIME_ZONE).toInstant();
        }
        return new Criteria(resolvedPeriod, resolvedTiming, resolvedPage, resolvedSize, TIME_ZONE, start, end);
    }

    /** Calculated business criteria. Calendar bounds are start-inclusive/end-exclusive; ALL_TIME has neither. */
    public record Criteria(LeaderboardPeriod period, boolean timerEnabled, int page, int size,
            ZoneId timeZone, Instant periodStart, Instant periodEnd) {}
}

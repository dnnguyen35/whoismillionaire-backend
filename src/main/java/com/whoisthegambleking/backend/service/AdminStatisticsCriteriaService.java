package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;

/** Server-owned event windows and immutable rule scope. Caller authorizes before resolving time. */
@Service
public class AdminStatisticsCriteriaService {
    private static final ZoneId TIME_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private final Clock clock;

    public AdminStatisticsCriteriaService(Clock clock) { this.clock = clock; }

    public Criteria resolve(AdminStatisticsPeriod period, UUID ruleSetId) {
        var resolvedPeriod = period == null ? AdminStatisticsPeriod.ALL_TIME : period;
        Instant generatedAt = clock.instant();
        LocalDate startDate = switch (resolvedPeriod) {
            case DAY -> generatedAt.atZone(TIME_ZONE).toLocalDate();
            case WEEK -> generatedAt.atZone(TIME_ZONE).toLocalDate()
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case ALL_TIME -> null;
        };
        Instant start = null;
        Instant end = null;
        if (startDate != null) {
            start = startDate.atStartOfDay(TIME_ZONE).toInstant();
            var endDate = resolvedPeriod == AdminStatisticsPeriod.WEEK ? startDate.plusWeeks(1) : startDate.plusDays(1);
            end = endDate.atStartOfDay(TIME_ZONE).toInstant();
        }
        return new Criteria(resolvedPeriod, ruleSetId, TIME_ZONE, start, end, generatedAt);
    }

    /** ALL_TIME has no bounds; a null rule selects all versions. generatedAt is capture time, not DB as-of time. */
    public record Criteria(AdminStatisticsPeriod period, UUID ruleSetId, ZoneId timeZone,
            Instant periodStart, Instant periodEnd, Instant generatedAt) {}
}

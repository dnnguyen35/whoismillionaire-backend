package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Pure service calendar/scope behavior; no Spring, DB, network or record-accessor tests. */
class AdminStatisticsCriteriaServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-12T04:00:00.123456789Z");

    private AdminStatisticsCriteriaService service(Instant at) {
        return new AdminStatisticsCriteriaService(Clock.fixed(at, ZoneId.of("America/New_York")));
    }

    @Test void defaultsSelectAllTimeAndAllVersionsWithUnmodifiedCaptureTime() {
        var result = service(NOW).resolve(null, null);
        assertThat(result.period()).isEqualTo(AdminStatisticsPeriod.ALL_TIME);
        assertThat(result.ruleSetId()).isNull();
        assertThat(result.periodStart()).isNull(); assertThat(result.periodEnd()).isNull();
        assertThat(result.timeZone()).isEqualTo(ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(result.generatedAt()).isEqualTo(NOW);
    }

    @Test void explicitAllTimePreservesHistoricalV4RuleWithoutCreatingCalendarBounds() {
        UUID rule = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
        var result = service(NOW).resolve(AdminStatisticsPeriod.ALL_TIME, rule);
        assertThat(result.ruleSetId()).isEqualTo(rule);
        assertThat(result.period()).isEqualTo(AdminStatisticsPeriod.ALL_TIME);
        assertThat(result.periodStart()).isNull(); assertThat(result.periodEnd()).isNull();
        assertThat(result.generatedAt()).isEqualTo(NOW);
    }

    @ParameterizedTest @CsvSource({
            "2026-12-12T16:59:59.999999999Z,2026-12-11T17:00:00Z,2026-12-12T17:00:00Z",
            "2026-12-12T17:00:00Z,2026-12-12T17:00:00Z,2026-12-13T17:00:00Z"})
    void vietnamDayMovesAtExactMidnightRegardlessOfClockZone(String at, String start, String end) {
        var now = Instant.parse(at);
        UUID rule = new UUID(0, 7);
        var result = service(now).resolve(AdminStatisticsPeriod.DAY, rule);
        assertThat(result.period()).isEqualTo(AdminStatisticsPeriod.DAY); assertThat(result.ruleSetId()).isEqualTo(rule);
        assertThat(result.periodStart()).isEqualTo(Instant.parse(start)); assertThat(result.periodEnd()).isEqualTo(Instant.parse(end));
        assertThat(result.timeZone()).isEqualTo(ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(result.generatedAt()).isEqualTo(now);
        assertThat(now).isAfterOrEqualTo(result.periodStart()).isBefore(result.periodEnd());
    }

    @ParameterizedTest @CsvSource({
            "2027-01-03T16:59:59.999999999Z,2026-12-27T17:00:00Z,2027-01-03T17:00:00Z",
            "2027-01-03T17:00:00Z,2027-01-03T17:00:00Z,2027-01-10T17:00:00Z"})
    void mondayWeekHandlesYearRolloverAndExactStartBoundary(String at, String start, String end) {
        var now = Instant.parse(at);
        var result = service(now).resolve(AdminStatisticsPeriod.WEEK, null);
        assertThat(result.period()).isEqualTo(AdminStatisticsPeriod.WEEK); assertThat(result.ruleSetId()).isNull();
        assertThat(result.periodStart()).isEqualTo(Instant.parse(start)); assertThat(result.periodEnd()).isEqualTo(Instant.parse(end));
        assertThat(result.generatedAt()).isEqualTo(now);
        assertThat(now).isAfterOrEqualTo(result.periodStart()).isBefore(result.periodEnd());
    }

    @Test void leapDayEndsAtVietnamMarchMidnight() {
        var result = service(Instant.parse("2028-02-29T12:00:00Z")).resolve(AdminStatisticsPeriod.DAY, null);
        assertThat(result.periodStart()).isEqualTo(Instant.parse("2028-02-28T17:00:00Z"));
        assertThat(result.periodEnd()).isEqualTo(Instant.parse("2028-02-29T17:00:00Z"));
    }

    @Test void oneClockSampleKeepsMetadataAndCalendarOnTheSameSideOfMondayMidnight() {
        var clock = mock(Clock.class);
        var before = Instant.parse("2027-01-03T16:59:59.999999999Z");
        when(clock.instant()).thenReturn(before, Instant.parse("2027-01-03T17:00:00Z"));
        var result = new AdminStatisticsCriteriaService(clock).resolve(AdminStatisticsPeriod.WEEK, null);
        assertThat(result.generatedAt()).isEqualTo(before);
        assertThat(result.periodStart()).isEqualTo(Instant.parse("2026-12-27T17:00:00Z"));
        assertThat(result.periodEnd()).isEqualTo(Instant.parse("2027-01-03T17:00:00Z"));
        verify(clock, times(1)).instant();
    }
}

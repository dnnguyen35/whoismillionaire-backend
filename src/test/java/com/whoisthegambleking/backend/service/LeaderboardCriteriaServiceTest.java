package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.exception.AppException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Pure calendar/default/bounds policy: no Spring, database, external services or record-accessor tests. */
class LeaderboardCriteriaServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-12T04:00:00Z");

    private LeaderboardCriteriaService service(Instant now) {
        // A different Clock zone must not replace the agreed leaderboard calendar zone.
        return new LeaderboardCriteriaService(Clock.fixed(now, ZoneId.of("America/New_York")));
    }

    @Test void omittedCriteriaResolveToTimedAllTimeAndDefaultPageWithoutInventedBounds() {
        var result = service(NOW).resolve(null, null, null, null);
        assertThat(result.period()).isEqualTo(LeaderboardPeriod.ALL_TIME);
        assertThat(result.timerEnabled()).isTrue();
        assertThat(result.page()).isZero(); assertThat(result.size()).isEqualTo(20);
        assertThat(result.timeZone()).isEqualTo(ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(result.periodStart()).isNull(); assertThat(result.periodEnd()).isNull();
    }

    @ParameterizedTest @CsvSource({"0,1", "10000,100"})
    void explicitUntimedAllTimeRetainsValidPaginationExtremes(int page, int size) {
        var result = service(NOW).resolve(LeaderboardPeriod.ALL_TIME, false, page, size);
        assertThat(result.period()).isEqualTo(LeaderboardPeriod.ALL_TIME);
        assertThat(result.timerEnabled()).isFalse();
        assertThat(result.page()).isEqualTo(page); assertThat(result.size()).isEqualTo(size);
        assertThat(result.page() * result.size()).isEqualTo(page == 0 ? 0 : 1000000);
        assertThat(result.periodStart()).isNull(); assertThat(result.periodEnd()).isNull();
    }

    @ParameterizedTest @CsvSource({
            "2026-12-12T16:59:59.999999999Z,2026-12-11T17:00:00Z,2026-12-12T17:00:00Z",
            "2026-12-12T17:00:00Z,2026-12-12T17:00:00Z,2026-12-13T17:00:00Z"})
    void dayUsesVietnamMidnightsAndMovesToTheNextWindowAtTheExactBoundary(String at, String start, String end) {
        var now = Instant.parse(at);
        var result = service(now).resolve(LeaderboardPeriod.DAY, true, 0, 20);
        assertThat(result.period()).isEqualTo(LeaderboardPeriod.DAY);
        assertThat(result.timerEnabled()).isTrue();
        assertThat(result.periodStart()).isEqualTo(Instant.parse(start));
        assertThat(result.periodEnd()).isEqualTo(Instant.parse(end));
        assertThat(now).isAfterOrEqualTo(result.periodStart()).isBefore(result.periodEnd());
    }

    @ParameterizedTest @CsvSource({
            "2027-01-03T16:59:59.999999999Z,2026-12-27T17:00:00Z,2027-01-03T17:00:00Z",
            "2027-01-03T17:00:00Z,2027-01-03T17:00:00Z,2027-01-10T17:00:00Z"})
    void weekStartsMondayInVietnamIncludingYearRolloverAndTheExactMondayBoundary(String at, String start, String end) {
        var now = Instant.parse(at);
        var result = service(now).resolve(LeaderboardPeriod.WEEK, false, 0, 20);
        assertThat(result.period()).isEqualTo(LeaderboardPeriod.WEEK);
        assertThat(result.timerEnabled()).isFalse();
        assertThat(result.periodStart()).isEqualTo(Instant.parse(start));
        assertThat(result.periodEnd()).isEqualTo(Instant.parse(end));
        assertThat(now).isAfterOrEqualTo(result.periodStart()).isBefore(result.periodEnd());
    }

    @ParameterizedTest @CsvSource({"-1,20", "10001,20", "0,0", "0,101"})
    void invalidPageBoundsReturnTheStableApplicationErrorBeforeSamplingTime(int page, int size) {
        var clock = mock(Clock.class);
        var failure = catchThrowableOfType(AppException.class,
                () -> new LeaderboardCriteriaService(clock).resolve(null, null, page, size));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILTER);
        assertThat(failure.getStatus()).isEqualTo(ErrorCode.INVALID_FILTER.getStatus());
        verifyNoInteractions(clock);
    }

    @Test void oneClockSampleKeepsTheWholeWeekWindowOnTheSameSideOfMidnight() {
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2027-01-03T16:59:59.999999999Z"),
                Instant.parse("2027-01-03T17:00:00Z"));
        var result = new LeaderboardCriteriaService(clock).resolve(LeaderboardPeriod.WEEK, null, null, null);
        assertThat(result.periodStart()).isEqualTo(Instant.parse("2026-12-27T17:00:00Z"));
        assertThat(result.periodEnd()).isEqualTo(Instant.parse("2027-01-03T17:00:00Z"));
        verify(clock, times(1)).instant();
    }
}

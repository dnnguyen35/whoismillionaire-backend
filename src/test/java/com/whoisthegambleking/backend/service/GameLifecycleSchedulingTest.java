package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.GameLifecycleScheduling;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.projection.GameLifecycleCandidate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.scheduling.TaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Batch policy units plus scoped registration checks with a captured scheduler, never a live timer. */
class GameLifecycleSchedulingTest {
    private static final Instant NOW = Instant.parse("2026-12-08T04:00:00.123456789Z");
    private static final Instant CUTOFF = NOW.truncatedTo(ChronoUnit.MICROS);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameReconciliationService reconciliation = mock(GameReconciliationService.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test void emptyBoundedScanReturnsZeroCountsWithoutProcessing() {
        when(games.findDueLifecycleCandidates(CUTOFF, 1000)).thenReturn(List.of());
        assertThat(new GameLifecycleBatchService(games, reconciliation, clock, 1000).runBatch())
                .isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
        verify(games).findDueLifecycleCandidates(CUTOFF, 1000);
        verifyNoInteractions(reconciliation);
    }

    @Test void failureDoesNotStopLaterCandidatesAndDiscoveryOrderIsRetained() {
        var first = new GameLifecycleCandidate(new UUID(0, 1), new UUID(0, 11), CUTOFF.minusSeconds(2));
        var second = new GameLifecycleCandidate(new UUID(0, 2), new UUID(0, 12), CUTOFF.minusSeconds(1));
        var third = new GameLifecycleCandidate(new UUID(0, 3), new UUID(0, 13), CUTOFF);
        when(games.findDueLifecycleCandidates(CUTOFF, 3)).thenReturn(List.of(first, second, third));
        org.mockito.Mockito.doThrow(new IllegalStateException("private persistence details"))
                .when(reconciliation).reconcile(second.playerId(), second.sessionId());
        assertThat(new GameLifecycleBatchService(games, reconciliation, clock, 3).runBatch())
                .isEqualTo(new GameLifecycleBatchService.Result(3, 2, 1));
        var order = inOrder(reconciliation);
        order.verify(reconciliation).reconcile(first.playerId(), first.sessionId());
        order.verify(reconciliation).reconcile(second.playerId(), second.sessionId());
        order.verify(reconciliation).reconcile(third.playerId(), third.sessionId());
    }

    @Test void discoveryFailurePropagatesToScheduledFailureBoundary() {
        when(games.findDueLifecycleCandidates(CUTOFF, 100)).thenThrow(new DataAccessResourceFailureException("unavailable"));
        assertThatThrownBy(() -> new GameLifecycleBatchService(games, reconciliation, clock, 100).runBatch())
                .isInstanceOf(DataAccessResourceFailureException.class);
        verifyNoInteractions(reconciliation);
    }

    @ParameterizedTest @ValueSource(ints = {0, 1001})
    void invalidBatchLimitCannotCreateAnUnboundedOrDisabledWorker(int size) {
        assertThatThrownBy(() -> new GameLifecycleBatchService(games, reconciliation, clock, size))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(games, reconciliation);
    }

    @Test void disabledConfigurationRegistersNoBackgroundWork() {
        var scheduler = mock(TaskScheduler.class);
        var batches = mock(GameLifecycleBatchService.class);
        new ApplicationContextRunner().withUserConfiguration(GameLifecycleScheduling.class)
                .withBean(TaskScheduler.class, () -> scheduler)
                .withBean(GameLifecycleBatchService.class, () -> batches)
                .withPropertyValues("app.game-lifecycle.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(GameLifecycleScheduling.class);
                    verifyNoInteractions(scheduler, batches);
                });
    }

    @Test void enabledConfigurationRegistersFixedDelayAndRepeatedRunsSurviveScanFailure() {
        var scheduler = mock(TaskScheduler.class);
        var batches = mock(GameLifecycleBatchService.class);
        when(scheduler.scheduleWithFixedDelay(any(Runnable.class), any(Instant.class), any(Duration.class)))
                .thenReturn(mock(ScheduledFuture.class));
        when(batches.runBatch()).thenThrow(new DataAccessResourceFailureException("private database details"))
                .thenReturn(new GameLifecycleBatchService.Result(0, 0, 0));
        new ApplicationContextRunner().withUserConfiguration(GameLifecycleScheduling.class)
                .withBean(TaskScheduler.class, () -> scheduler)
                .withBean(GameLifecycleBatchService.class, () -> batches)
                .withPropertyValues("app.game-lifecycle.enabled=true", "app.game-lifecycle.poll-interval=2500")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(GameLifecycleScheduling.class);
                    var runnable = ArgumentCaptor.forClass(Runnable.class);
                    var delay = ArgumentCaptor.forClass(Duration.class);
                    verify(scheduler).scheduleWithFixedDelay(runnable.capture(), any(Instant.class), delay.capture());
                    assertThat(delay.getValue()).isEqualTo(Duration.ofMillis(2500));
                    verifyNoInteractions(batches);
                    runnable.getValue().run(); runnable.getValue().run();
                    verify(batches, times(2)).runBatch();
                });
    }
}

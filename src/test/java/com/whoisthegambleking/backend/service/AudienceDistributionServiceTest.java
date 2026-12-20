package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AudienceDistributionServiceTest {
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final AudienceDistributionService distribution = new AudienceDistributionService(random);

    @ParameterizedTest
    @CsvSource({"A,26,24,25,25", "B,24,26,25,25", "C,24,25,26,25", "D,24,25,25,26"})
    void smallestFeasibleMaximumPreservesEveryCorrectLabelAndReservesCapacity(String correct, int a, int b, int c, int d) {
        when(random.nextInt(anyInt(), anyInt())).thenAnswer(call -> call.getArgument(0));

        var poll = distribution.generate(correct, List.of());

        assertThat(poll).isEqualTo(Map.of("A", a, "B", b, "C", c, "D", d));
        assertThat(poll.keySet()).containsExactly("A", "B", "C", "D");
        assertThat(poll.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
        assertThat(poll.entrySet().stream().filter(entry -> !entry.getKey().equals(correct)))
                .allSatisfy(entry -> assertThat(entry.getValue()).isLessThan(poll.get(correct)));
    }

    @Test void unanimousPollLeavesAllWrongLabelsAtZero() {
        when(random.nextInt(26, 101)).thenReturn(100);

        assertThat(distribution.generate("B", List.of())).isEqualTo(Map.of("A", 0, "B", 100, "C", 0, "D", 0));
    }

    @Test void interiorAllocationCanReachZeroAndOneBelowCorrectWithoutLosingTheTotal() {
        when(random.nextInt(26, 101)).thenReturn(40);
        when(random.nextInt(0, 40)).thenReturn(0);
        when(random.nextInt(21, 40)).thenReturn(21);

        assertThat(distribution.generate("B", List.of())).isEqualTo(Map.of("A", 0, "B", 40, "C", 21, "D", 39));
    }

    @ParameterizedTest @CsvSource({"51,49", "100,0"})
    void afterFiftyFiftyEliminatedLabelsStayZeroAndCorrectKeepsStrictMajority(int correct, int wrong) {
        when(random.nextInt(51, 101)).thenReturn(correct);

        var poll = distribution.generate("C", List.of("B", "A"));

        assertThat(poll).isEqualTo(Map.of("A", 0, "B", 0, "C", correct, "D", wrong));
        assertThat(poll.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
    }

    static Stream<Arguments> malformedSavedInputs() {
        return Stream.of(Arguments.of(null, List.of()), Arguments.of("Z", List.of()),
                Arguments.of("B", null), Arguments.of("B", List.of("A")),
                Arguments.of("B", List.of("A", "A")), Arguments.of("B", List.of("B", "C")),
                Arguments.of("B", List.of("A", "Z")), Arguments.of("B", Arrays.asList("A", null)));
    }

    @ParameterizedTest @MethodSource("malformedSavedInputs")
    void rejectsMalformedKeyOrEliminationsBeforeDrawingRandomness(String correct, List<String> eliminated) {
        var error = catchThrowableOfType(AppException.class, () -> distribution.generate(correct, eliminated));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(random);
    }

    @Test void independentImmutableOutcomesDoNotChangeWithLaterCallsOrCallerInputMutation() {
        when(random.nextInt(anyInt(), anyInt())).thenAnswer(call -> call.getArgument(0));
        var first = distribution.generate("B", List.of());
        var eliminated = new ArrayList<>(List.of("A", "C"));
        var second = distribution.generate("D", eliminated);
        eliminated.clear();

        assertThat(first).isEqualTo(Map.of("A", 24, "B", 26, "C", 25, "D", 25));
        assertThat(second).isEqualTo(Map.of("A", 0, "B", 49, "C", 0, "D", 51));
        assertThatThrownBy(() -> first.put("B", 0)).isInstanceOf(UnsupportedOperationException.class);
    }
}

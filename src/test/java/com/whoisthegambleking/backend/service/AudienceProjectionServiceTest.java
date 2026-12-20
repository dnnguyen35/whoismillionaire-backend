package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class AudienceProjectionServiceTest {
    private final AudienceProjectionService projection = new AudienceProjectionService();

    private static Map<String, Integer> poll(int a, int b, int c, int d) {
        return Map.of("A", a, "B", b, "C", c, "D", d);
    }

    static Stream<Arguments> correctLabelMappings() {
        return Stream.of(
                Arguments.of("A", poll(40, 39, 21, 0), List.of("C", "D"), poll(51, 49, 0, 0)),
                Arguments.of("B", poll(39, 40, 21, 0), List.of("D", "C"), poll(49, 51, 0, 0)),
                Arguments.of("C", poll(39, 21, 40, 0), List.of("B", "D"), poll(49, 0, 51, 0)),
                Arguments.of("D", poll(39, 21, 0, 40), List.of("C", "B"), poll(49, 0, 0, 51)));
    }

    @ParameterizedTest @MethodSource("correctLabelMappings")
    void normalizesOriginalVotesAndRoundsUpToStrictMajorityForEveryCorrectLabel(String correct,
            Map<String, Integer> original, List<String> eliminated, Map<String, Integer> expected) {
        var result = projection.project(original, correct, eliminated);

        assertThat(result).isEqualTo(expected);
        assertThat(result.keySet()).containsExactly("A", "B", "C", "D");
        assertThat(result.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
    }

    @Test void exactRatioDoesNotAddAnUnnecessaryPercentagePoint() {
        assertThat(projection.project(poll(10, 40, 30, 20), "B", List.of("C", "D")))
                .isEqualTo(poll(20, 80, 0, 0));
    }

    @Test void survivingWrongOptionWithNoVotesGivesCorrectOneHundredPercent() {
        assertThat(projection.project(poll(20, 55, 0, 25), "B", List.of("A", "D")))
                .isEqualTo(poll(0, 100, 0, 0));
    }

    @Test void projectionIsRepeatableIdempotentAndImmutableWithoutMutatingOrAliasingOriginalInputs() {
        var original = new LinkedHashMap<>(poll(39, 40, 21, 0));
        var before = Map.copyOf(original);
        var eliminated = new ArrayList<>(List.of("C", "D"));
        var result = projection.project(original, "B", eliminated);

        assertThat(original).isEqualTo(before);
        assertThat(eliminated).containsExactly("C", "D");
        assertThat(projection.project(original, "B", eliminated)).isEqualTo(result);
        assertThat(projection.project(result, "B", eliminated)).isEqualTo(result);
        original.put("B", 0); eliminated.clear();
        assertThat(result).isEqualTo(poll(49, 51, 0, 0));
        assertThatThrownBy(() -> result.put("B", 0)).isInstanceOf(UnsupportedOperationException.class);
    }

    static Stream<Arguments> malformedMappings() {
        return Stream.of(Arguments.of(null, List.of("C", "D")), Arguments.of("Z", List.of("C", "D")),
                Arguments.of("B", null), Arguments.of("B", List.of("C")),
                Arguments.of("B", List.of("C", "C")), Arguments.of("B", List.of("B", "C")),
                Arguments.of("B", List.of("C", "Z")), Arguments.of("B", Arrays.asList("C", null)));
    }

    @ParameterizedTest @MethodSource("malformedMappings")
    void rejectsMalformedTrustedCorrectOrEliminatedLabels(String correct, List<String> eliminated) {
        var original = poll(39, 40, 21, 0);
        var error = catchThrowableOfType(AppException.class, () -> projection.project(original, correct, eliminated));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(original).isEqualTo(poll(39, 40, 21, 0));
    }

    private static Map<String, Integer> changedPoll(String option, Integer value) {
        var changed = new LinkedHashMap<>(poll(39, 40, 21, 0));
        changed.put(option, value);
        return changed;
    }

    static Stream<Arguments> malformedPolls() {
        return Stream.of(Arguments.of((Object) null),
                Arguments.of(Map.of("A", 39, "B", 40, "C", 21)),
                Arguments.of(Map.of("A", 39, "B", 40, "C", 21, "Z", 0)),
                Arguments.of(changedPoll("B", null)), Arguments.of(changedPoll("A", -1)),
                Arguments.of(changedPoll("C", Integer.MAX_VALUE)), Arguments.of(poll(39, 40, 20, 0)),
                Arguments.of(poll(30, 30, 20, 20)), Arguments.of(poll(40, 30, 20, 10)));
    }

    @ParameterizedTest @MethodSource("malformedPolls")
    void rejectsCorruptSavedShapeRangeTotalOrCorrectMaximum(Map<String, Integer> original) {
        var before = original == null ? null : new LinkedHashMap<>(original);
        var error = catchThrowableOfType(AppException.class, () -> projection.project(original, "B", List.of("C", "D")));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(original).isEqualTo(before);
    }
}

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
import java.util.random.RandomGenerator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ExpertPanelOptionServiceTest {
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final ExpertPanelOptionService options = new ExpertPanelOptionService(random);

    @ParameterizedTest
    @CsvSource({"A,B,D", "B,A,D", "C,A,D", "D,A,C"})
    void everyFrozenCorrectLabelPreservesPositionAndSelectsFromItsWrongLabels(String correct, String first, String third) {
        when(random.nextInt(3)).thenReturn(0, 2);

        var result = options.selectSuggestedOptions(List.of(false, true, false), correct, List.of());

        assertThat(result).containsExactly(first, correct, third);
        verify(random, times(2)).nextInt(3);
        verifyNoMoreInteractions(random);
    }

    @Test void allCorrectDecisionsUseOnlyTheSavedKeyWithoutDrawing() {
        assertThat(options.selectSuggestedOptions(List.of(true, true, true), "B", List.of()))
                .containsExactly("B", "B", "B");
        verifyNoInteractions(random);
    }

    @Test void fiftyFiftyUsesTheOnlySurvivingWrongLabelWithoutDrawingOrChangingDecisions() {
        assertThat(options.selectSuggestedOptions(List.of(false, true, false), "B", List.of("D", "A")))
                .containsExactly("C", "B", "C");
        verifyNoInteractions(random);
    }

    @Test void independentWrongPositionsMayAgreeOnTheSameOption() {
        when(random.nextInt(3)).thenReturn(1);

        assertThat(options.selectSuggestedOptions(List.of(false, false, false), "B", List.of()))
                .containsExactly("C", "C", "C");
        verify(random, times(3)).nextInt(3);
        verifyNoMoreInteractions(random);
    }

    @Test void outputsAreImmutableAndDoNotMutateInputsOrEarlierResults() {
        var decisions = new ArrayList<>(List.of(true, false, true));
        var eliminated = new ArrayList<String>();
        when(random.nextInt(3)).thenReturn(0, 2);

        var first = options.selectSuggestedOptions(decisions, "B", eliminated);
        var second = options.selectSuggestedOptions(decisions, "B", eliminated);

        assertThat(decisions).containsExactly(true, false, true);
        assertThat(eliminated).isEmpty();
        assertThatThrownBy(() -> first.set(0, "A")).isInstanceOf(UnsupportedOperationException.class);
        decisions.set(0, false);
        eliminated.add("A");
        assertThat(first).containsExactly("B", "A", "B");
        assertThat(second).containsExactly("B", "D", "B");
    }

    private static Stream<Arguments> invalidMappings() {
        var valid = List.of(true, false, true);
        return Stream.of(
                Arguments.of("missing decisions", null, "B", List.of()),
                Arguments.of("wrong panel size", List.of(true, false), "B", List.of()),
                Arguments.of("missing decision", Arrays.asList(true, null, false), "B", List.of()),
                Arguments.of("missing key", valid, null, List.of()),
                Arguments.of("unknown key", valid, "Z", List.of()),
                Arguments.of("missing eliminations", valid, "B", null),
                Arguments.of("wrong elimination count", valid, "B", List.of("A")),
                Arguments.of("duplicate eliminations", valid, "B", List.of("A", "A")),
                Arguments.of("unknown eliminated label", valid, "B", List.of("A", "Z")),
                Arguments.of("missing eliminated label", valid, "B", Arrays.asList("A", null)),
                Arguments.of("correct label eliminated", valid, "B", List.of("A", "B")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidMappings")
    void rejectsCorruptTrustedInputBeforeAnyOptionDraw(String scenario, List<Boolean> decisions,
            String correct, List<String> eliminated) {
        var error = catchThrowableOfType(AppException.class,
                () -> options.selectSuggestedOptions(decisions, correct, eliminated));

        assertThat(error).as(scenario).isNotNull();
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(random);
    }
}

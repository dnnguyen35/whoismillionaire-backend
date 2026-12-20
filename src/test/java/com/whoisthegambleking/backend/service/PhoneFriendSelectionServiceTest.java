package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.random.RandomGenerator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PhoneFriendSelectionServiceTest {
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final PhoneFriendSelectionService selection = new PhoneFriendSelectionService(random);

    @ParameterizedTest
    @CsvSource({"1, 94, true", "1, 95, false", "2, 84, true", "2, 85, false",
            "3, 69, true", "3, 70, false"})
    void appliesExactTierThresholdWithOneDraw(int tier, int draw, boolean expected) {
        when(random.nextInt(100)).thenReturn(draw);

        assertThat(selection.selectCorrectAnswer(tier)).isEqualTo(expected);
        verify(random).nextInt(100);
        verifyNoMoreInteractions(random);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4})
    void rejectsCorruptSavedTierBeforeRandomness(int tier) {
        var error = catchThrowableOfType(AppException.class, () -> selection.selectCorrectAnswer(tier));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(random);
    }
    @ParameterizedTest
    @CsvSource({"A,0,B", "B,1,C", "D,2,C"})
    void wrongSuggestionUsesAvailableOriginalLabels(String correct, int index, String expected) {
        when(random.nextInt(100)).thenReturn(99);
        when(random.nextInt(3)).thenReturn(index);
        assertThat(selection.selectSuggestedOption(1, correct, List.of())).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void afterFiftyFiftyKeepsCorrectnessDrawAndNeverSuggestsRemovedLabels(boolean correct) {
        when(random.nextInt(100)).thenReturn(correct ? 0 : 99);
        assertThat(selection.selectSuggestedOption(3, "B", List.of("A", "D"))).isEqualTo(correct ? "B" : "C");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "correct", "duplicate", "unknown", "count"})
    void invalidSavedOptionMappingRejectsBeforeRandomness(String bad) {
        List<String> eliminated = switch (bad) {
            case "missing" -> null;
            case "correct" -> List.of("A", "B");
            case "duplicate" -> List.of("A", "A");
            case "unknown" -> List.of("A", "Z");
            default -> List.of("A");
        };
        var error = catchThrowableOfType(AppException.class,
                () -> selection.selectSuggestedOption(1, "B", eliminated));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(random);
    }

}

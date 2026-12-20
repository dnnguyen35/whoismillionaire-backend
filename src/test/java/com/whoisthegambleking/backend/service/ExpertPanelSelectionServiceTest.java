package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ExpertPanelSelectionServiceTest {
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final ExpertPanelSelectionService selection = new ExpertPanelSelectionService(random);

    @Test void tierOneMakesAllThreeCorrectWithoutDrawing() {
        assertThat(selection.selectCorrectAnswers(1)).containsExactly(true, true, true);
        verifyNoInteractions(random);
    }

    @ParameterizedTest
    @CsvSource({"0,false,true,true", "1,true,false,true", "2,true,true,false"})
    void tierTwoChoosesExactlyOneWrongPosition(int wrongPosition, boolean first, boolean second, boolean third) {
        when(random.nextInt(3)).thenReturn(wrongPosition);

        assertThat(selection.selectCorrectAnswers(2)).containsExactly(first, second, third);
        verify(random).nextInt(3);
        verifyNoMoreInteractions(random);
    }

    @ParameterizedTest
    @CsvSource({"64,65,0,true,false,true", "65,64,99,false,true,false"})
    void tierThreeUsesSeparateDrawsAndExactSixtyFivePercentBoundary(int firstDraw, int secondDraw, int thirdDraw,
            boolean first, boolean second, boolean third) {
        when(random.nextInt(100)).thenReturn(firstDraw, secondDraw, thirdDraw);

        assertThat(selection.selectCorrectAnswers(3)).containsExactly(first, second, third);
        verify(random, times(3)).nextInt(100);
        verifyNoMoreInteractions(random);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4})
    void invalidSavedTierRejectsBeforeRandomness(int tier) {
        var error = catchThrowableOfType(AppException.class, () -> selection.selectCorrectAnswers(tier));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(random);
    }

    @Test void returnedPanelCannotBeChangedOrReusedAsMutableStateAcrossCalls() {
        when(random.nextInt(3)).thenReturn(0, 2);
        var first = selection.selectCorrectAnswers(2);
        var second = selection.selectCorrectAnswers(2);

        assertThatThrownBy(() -> first.set(0, true)).isInstanceOf(UnsupportedOperationException.class);
        assertThat(first).containsExactly(false, true, true);
        assertThat(second).containsExactly(true, true, false);
    }
}

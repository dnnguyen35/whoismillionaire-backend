package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FiftyFiftySelectionServiceTest {
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final FiftyFiftySelectionService selection = new FiftyFiftySelectionService(random);

    @ParameterizedTest
    @CsvSource({"A, 0, C, D", "B, 1, A, D", "C, 2, A, B", "D, 0, B, C"})
    void preservesEveryCorrectLabelAndCanRetainEachWrongChoice(String correct, int retainedIndex,
            String firstEliminated, String secondEliminated) {
        when(random.nextInt(3)).thenReturn(retainedIndex);

        var eliminated = selection.selectEliminatedOptions(correct);

        assertThat(eliminated).containsExactly(firstEliminated, secondEliminated);
        assertThat(eliminated).doesNotContain(correct);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "Z")
    void rejectsMissingOrCorruptSavedAnswerBeforeDrawingRandomness(String correct) {
        var error = catchThrowableOfType(AppException.class, () -> selection.selectEliminatedOptions(correct));

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(random);
    }

    @Test
    void independentSelectionsDoNotMutateEarlierOutcomeOrCacheAcrossQuestions() {
        when(random.nextInt(3)).thenReturn(0, 2);

        var first = selection.selectEliminatedOptions("A");
        var second = selection.selectEliminatedOptions("D");

        assertThat(first).containsExactly("C", "D");
        assertThat(second).containsExactly("A", "B");
    }
}

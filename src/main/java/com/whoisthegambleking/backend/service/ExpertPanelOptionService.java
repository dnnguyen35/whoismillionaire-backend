package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

/** Maps trusted correctness decisions to saved source labels. Caller persists the first accepted panel. */
@Service
public class ExpertPanelOptionService {
    private static final List<String> OPTIONS = List.of("A", "B", "C", "D");
    private final RandomGenerator random;

    public ExpertPanelOptionService(RandomGenerator random) {
        this.random = Objects.requireNonNull(random);
    }

    public List<String> selectSuggestedOptions(List<Boolean> correctAnswers, String correctOption,
            List<String> eliminatedOptions) {
        validate(correctAnswers, correctOption, eliminatedOptions);
        var decisions = List.copyOf(correctAnswers);
        var eliminated = List.copyOf(eliminatedOptions);
        var wrongOptions = OPTIONS.stream().filter(option -> !option.equals(correctOption)
                && !eliminated.contains(option)).toList();
        var suggestions = new ArrayList<String>(3);
        for (boolean correct : decisions) {
            if (correct) {
                suggestions.add(correctOption);
            } else {
                int index = wrongOptions.size() == 1 ? 0 : random.nextInt(wrongOptions.size());
                suggestions.add(wrongOptions.get(index));
            }
        }
        return List.copyOf(suggestions);
    }

    private void validate(List<Boolean> correctAnswers, String correctOption, List<String> eliminatedOptions) {
        if (correctAnswers == null || correctAnswers.size() != 3 || correctAnswers.stream().anyMatch(Objects::isNull)
                || correctOption == null || !OPTIONS.contains(correctOption) || eliminatedOptions == null
                || (!eliminatedOptions.isEmpty() && eliminatedOptions.size() != 2)
                || new HashSet<>(eliminatedOptions).size() != eliminatedOptions.size()
                || eliminatedOptions.stream().anyMatch(option -> option == null || !OPTIONS.contains(option)
                        || option.equals(correctOption))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }
}

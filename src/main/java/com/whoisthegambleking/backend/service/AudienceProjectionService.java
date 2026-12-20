package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Derives current percentages after 50:50 without changing the original poll used for command replay. */
@Service
public class AudienceProjectionService {
    private static final List<String> OPTIONS = List.of("A", "B", "C", "D");

    public Map<String, Integer> project(Map<String, Integer> originalPoll, String correctOption,
            List<String> eliminatedOptions) {
        validate(originalPoll, correctOption, eliminatedOptions);
        String remainingWrong = OPTIONS.stream()
                .filter(option -> !option.equals(correctOption) && !eliminatedOptions.contains(option))
                .findFirst().orElseThrow();
        int originalCorrect = originalPoll.get(correctOption);
        int remainingTotal = originalCorrect + originalPoll.get(remainingWrong);
        // Exact ceiling keeps the correct option strictly above 50, including near-tied original shares.
        int correctPercentage = (100 * originalCorrect + remainingTotal - 1) / remainingTotal;
        var projected = new LinkedHashMap<String, Integer>();
        OPTIONS.forEach(option -> projected.put(option, 0));
        projected.put(correctOption, correctPercentage);
        projected.put(remainingWrong, 100 - correctPercentage);
        return Collections.unmodifiableMap(projected);
    }

    private void validate(Map<String, Integer> poll, String correctOption, List<String> eliminatedOptions) {
        if (correctOption == null || !OPTIONS.contains(correctOption) || eliminatedOptions == null
                || eliminatedOptions.size() != 2 || new HashSet<>(eliminatedOptions).size() != 2
                || eliminatedOptions.stream().anyMatch(option -> option == null
                        || !OPTIONS.contains(option) || option.equals(correctOption))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (poll == null || poll.size() != OPTIONS.size() || !poll.keySet().containsAll(OPTIONS)) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        int total = 0;
        for (String option : OPTIONS) {
            Integer share = poll.get(option);
            if (share == null || share < 0 || share > 100) throw new AppException(ErrorCode.INTERNAL_ERROR);
            total += share;
        }
        if (total != 100) throw new AppException(ErrorCode.INTERNAL_ERROR);
        for (String option : OPTIONS) {
            if (!option.equals(correctOption) && poll.get(option) >= poll.get(correctOption)) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
        }
    }
}

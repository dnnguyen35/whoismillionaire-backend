package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.random.RandomGenerator;

/** Internal first-use generation. Caller supplies the frozen key/eliminations and persists the accepted poll. */
@Service
public class AudienceDistributionService {
    private static final List<String> OPTIONS = List.of("A", "B", "C", "D");
    private final RandomGenerator random;

    public AudienceDistributionService(RandomGenerator random) {
        this.random = Objects.requireNonNull(random);
    }

    public Map<String, Integer> generate(String correctOption, List<String> eliminatedOptions) {
        validate(correctOption, eliminatedOptions);
        var eliminated = List.copyOf(eliminatedOptions);
        var wrongOptions = OPTIONS.stream()
                .filter(option -> !option.equals(correctOption) && !eliminated.contains(option)).toList();
        var percentages = new LinkedHashMap<String, Integer>();
        OPTIONS.forEach(option -> percentages.put(option, 0));
        // Four integer shares need at least 26 for a unique maximum; two need at least 51.
        int correct = random.nextInt(eliminated.isEmpty() ? 26 : 51, 101);
        percentages.put(correctOption, correct);
        int remaining = 100 - correct;
        for (int index = 0; index < wrongOptions.size(); index++) {
            int laterOptions = wrongOptions.size() - index - 1;
            int minimum = Math.max(0, remaining - laterOptions * (correct - 1));
            int maximum = Math.min(correct - 1, remaining);
            int share = minimum == maximum ? minimum : random.nextInt(minimum, maximum + 1);
            percentages.put(wrongOptions.get(index), share);
            remaining -= share;
        }
        return Collections.unmodifiableMap(percentages);
    }

    private void validate(String correctOption, List<String> eliminatedOptions) {
        if (correctOption == null || !OPTIONS.contains(correctOption) || eliminatedOptions == null
                || (!eliminatedOptions.isEmpty() && eliminatedOptions.size() != 2)
                || new HashSet<>(eliminatedOptions).size() != eliminatedOptions.size()
                || eliminatedOptions.stream().anyMatch(option -> option == null
                        || !OPTIONS.contains(option) || option.equals(correctOption))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }
}

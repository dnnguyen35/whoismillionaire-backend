package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.Objects;
import java.util.List;
import java.util.HashSet;
import java.util.random.RandomGenerator;

/** Internal correctness policy. Caller supplies the saved tier and persists the accepted outcome. */
@Service
public class PhoneFriendSelectionService {
    private static final List<String> OPTIONS = List.of("A", "B", "C", "D");
    private final RandomGenerator random;

    public PhoneFriendSelectionService(RandomGenerator random) {
        this.random = Objects.requireNonNull(random);
    }

    public boolean selectCorrectAnswer(int tier) {
        int correctPercent = switch (tier) {
            case 1 -> 95;
            case 2 -> 85;
            case 3 -> 70;
            default -> throw new AppException(ErrorCode.INTERNAL_ERROR);
        };
        return random.nextInt(100) < correctPercent;
    }

    public String selectSuggestedOption(int tier, String correctOption, List<String> eliminatedOptions) {
        if (correctOption == null || !OPTIONS.contains(correctOption) || eliminatedOptions == null
                || (!eliminatedOptions.isEmpty() && eliminatedOptions.size() != 2)
                || new HashSet<>(eliminatedOptions).size() != eliminatedOptions.size()
                || eliminatedOptions.stream().anyMatch(option -> option == null || !OPTIONS.contains(option)
                        || option.equals(correctOption))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (selectCorrectAnswer(tier)) return correctOption;
        var wrongOptions = OPTIONS.stream().filter(option -> !option.equals(correctOption)
                && !eliminatedOptions.contains(option)).toList();
        return wrongOptions.get(wrongOptions.size() == 1 ? 0 : random.nextInt(wrongOptions.size()));
    }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

/** Internal correctness decisions in panel order. Caller binds approved content and persists the accepted panel. */
@Service
public class ExpertPanelSelectionService {
    private final RandomGenerator random;

    public ExpertPanelSelectionService(RandomGenerator random) {
        this.random = Objects.requireNonNull(random);
    }

    public List<Boolean> selectCorrectAnswers(int tier) {
        return switch (tier) {
            case 1 -> List.of(true, true, true);
            case 2 -> {
                int wrongPosition = random.nextInt(3);
                yield List.of(wrongPosition != 0, wrongPosition != 1, wrongPosition != 2);
            }
            case 3 -> List.of(random.nextInt(100) < 65, random.nextInt(100) < 65, random.nextInt(100) < 65);
            default -> throw new AppException(ErrorCode.INTERNAL_ERROR);
        };
    }
}

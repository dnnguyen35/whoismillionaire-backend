package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

/** Internal selection only. Caller supplies the saved answer key and persists the first accepted result. */
@Service
public class FiftyFiftySelectionService {
    private static final List<String> OPTIONS = List.of("A", "B", "C", "D");
    private final RandomGenerator random;

    public FiftyFiftySelectionService(RandomGenerator random) {
        this.random = Objects.requireNonNull(random);
    }

    public List<String> selectEliminatedOptions(String correctOption) {
        if (correctOption == null || !OPTIONS.contains(correctOption)) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var wrongOptions = OPTIONS.stream().filter(option -> !option.equals(correctOption)).toList();
        var retainedWrongOption = wrongOptions.get(random.nextInt(wrongOptions.size()));
        return wrongOptions.stream().filter(option -> !option.equals(retainedWrongOption)).toList();
    }
}

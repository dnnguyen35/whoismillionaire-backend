package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;

public record GameAnswerRequest(@NotNull UUID requestId,
        @NotNull @Min(1) @Max(100) Integer questionNumber,
        @NotNull @Pattern(regexp = "[A-D]") String selectedOption) {}

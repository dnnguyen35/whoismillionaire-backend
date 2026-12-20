package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record GameQuestionCommandRequest(@NotNull UUID requestId,
        @NotNull @Min(1) @Max(100) Integer questionNumber) {}

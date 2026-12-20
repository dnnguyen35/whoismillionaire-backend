package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record QuestionReportCreateRequest(@NotNull UUID requestId,
        @NotNull @Min(1) @Max(100) Integer questionNumber,
        @NotBlank @Size(max = 2000) String description) {}

package com.whoisthegambleking.backend.dto.request;

import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record QuestionReportReviewRequest(@NotNull QuestionReportStatus status,
        @NotNull @PositiveOrZero Long expectedRevision,
        @NotBlank @Size(max = 1000) String reviewNote) {}

package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record AdvisorContentReviewRequest(@NotNull @PositiveOrZero Long expectedRevision) {
}

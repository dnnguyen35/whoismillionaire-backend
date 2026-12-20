package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record AudioReviewRequest(@NotNull @PositiveOrZero Long expectedRevision,
        @NotNull @PositiveOrZero Long expectedPublicationRevision) {}

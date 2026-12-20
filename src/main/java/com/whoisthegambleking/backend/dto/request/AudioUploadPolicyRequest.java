package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

public record AudioUploadPolicyRequest(@NotNull @Positive Long maxUploadBytes,
        @NotNull @PositiveOrZero Long expectedRevision) {}

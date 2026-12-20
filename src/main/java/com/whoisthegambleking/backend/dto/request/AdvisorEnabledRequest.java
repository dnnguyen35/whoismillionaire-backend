package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record AdvisorEnabledRequest(@NotNull Boolean enabled, @NotNull @PositiveOrZero Long expectedRevision) {
}

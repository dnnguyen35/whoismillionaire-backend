package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdvisorCreateRequest(@NotBlank @Size(max = 100) String displayName) {
}

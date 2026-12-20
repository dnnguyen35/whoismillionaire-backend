package com.whoisthegambleking.backend.dto.request;

import com.whoisthegambleking.backend.enums.AccountStatus;
import jakarta.validation.constraints.NotNull;

public record AccountStatusRequest(@NotNull AccountStatus status) {}

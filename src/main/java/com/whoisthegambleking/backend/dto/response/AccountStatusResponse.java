package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AccountStatus;
import java.time.Instant;
import java.util.UUID;

public record AccountStatusResponse(UUID accountId, AccountStatus status, Instant updatedAt) {}

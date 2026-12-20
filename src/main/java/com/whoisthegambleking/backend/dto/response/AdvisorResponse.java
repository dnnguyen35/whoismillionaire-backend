package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.UUID;

public record AdvisorResponse(UUID advisorId, String displayName, boolean enabled,
                              Instant createdAt, Instant updatedAt, long revision) {
}

package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.UUID;

/** A null policyId/timestamps and revision zero represent the unpersisted default. */
public record AudioUploadPolicyResponse(UUID policyId, long maxUploadBytes, long serverMaxBytes,
                                        long revision, Instant createdAt, Instant updatedAt) {
}

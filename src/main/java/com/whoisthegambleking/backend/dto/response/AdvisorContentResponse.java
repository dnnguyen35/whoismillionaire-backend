package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import java.time.Instant;
import java.util.UUID;

public record AdvisorContentResponse(UUID responseId, UUID advisorId, UUID questionVersionId,
                                     AdvisorResponseRole role, String suggestedOption, String contentText,
                                     AdvisorResponseStatus status, UUID approvedByAccountId, Instant approvedAt,
                                     Instant createdAt, Instant updatedAt, long revision) {
}

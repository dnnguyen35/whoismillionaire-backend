package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import java.time.Instant;
import java.util.UUID;

public record AudioUploadTicketResponse(UUID ticketId, UUID advisorResponseId, UUID requestId,
        AudioUploadTicketStatus status, Instant createdAt, Instant expiresAt, UUID completedAssetId,
        boolean replayed, AudioPresignedRequestResponse upload) {
    @Override public String toString() {
        return "AudioUploadTicketResponse[ticketId=" + ticketId + ", status=" + status + ", upload=[REDACTED]]";
    }
}

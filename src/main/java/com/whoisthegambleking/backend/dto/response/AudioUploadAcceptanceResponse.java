package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import java.time.Instant;
import java.util.UUID;

/** Immutable finalization receipt; status describes acceptance, not subsequent review state. */
public record AudioUploadAcceptanceResponse(UUID ticketId, UUID assetId, UUID advisorResponseId,
        AudioAssetStatus status, String contentType, long byteSize, long acceptedMaxBytes,
        long durationMillis, String contentSha256, Instant createdAt, Instant acceptedAt, boolean replayed) {
}

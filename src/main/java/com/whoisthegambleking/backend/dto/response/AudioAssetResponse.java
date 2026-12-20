package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import java.time.Instant;
import java.util.UUID;

public record AudioAssetResponse(UUID id, UUID advisorResponseId, AudioAssetStatus status,
        String contentType, long byteSize, long acceptedMaxBytes, long durationMillis,
        String contentSha256, UUID uploadedByAccountId, UUID approvedByAccountId,
        Instant approvedAt, Instant createdAt, Instant updatedAt, long revision) {}

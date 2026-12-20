package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.UUID;

/** Eligible is a business-state check,not an R2 availability or player playback capability. */
public record AudioPublicationResponse(UUID advisorResponseId, UUID assetId, long revision,
        boolean eligible, Instant updatedAt) {}

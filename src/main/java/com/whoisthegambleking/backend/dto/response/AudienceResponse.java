package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Receipts retain original percentages; current reads may project them for this exact saved question. */
public record AudienceResponse(UUID sessionId, int questionNumber, UUID questionVersionId,
        boolean timerEnabled, Map<String, Integer> percentages, List<String> eliminatedOptions, Instant usedAt) {}

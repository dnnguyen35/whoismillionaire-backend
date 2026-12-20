package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Original ordered panel and accepted window; audio capabilities are obtained separately. */
public record ExpertPanelResponse(UUID sessionId, int questionNumber, UUID questionVersionId,
        boolean timerEnabled, List<ExpertSuggestionResponse> experts, Instant usedAt, Instant expiresAt) {}

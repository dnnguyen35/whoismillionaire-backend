package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Saved source labels apply only to the identified question, including after the run advances. */
public record FiftyFiftyResponse(UUID sessionId, int questionNumber, UUID questionVersionId,
        boolean timerEnabled, List<String> eliminatedOptions, Instant usedAt) {}

package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.UUID;

/** Original suggestion and accepted window; contains no correctness flag, answer key or audio URL. */
public record PhoneFriendResponse(UUID sessionId, int questionNumber, UUID questionVersionId,
        boolean timerEnabled, UUID advisorId, UUID responseId, String suggestedOption,
        String contentText, Instant usedAt, Instant expiresAt) {}

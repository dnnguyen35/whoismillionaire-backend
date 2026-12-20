package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.QuestionStatus;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Administrative response. Never use this DTO for player-facing question APIs. */
public record QuestionResponse(long internalId, String id, UUID versionId, int version,
                               QuestionStatus status, int tier, int difficulty, String category,
                               String subcategory, String region, String question,
                               Map<String, String> options, String correctAnswer,
                               String explanation, String conceptKey, Instant createdAt) {
}

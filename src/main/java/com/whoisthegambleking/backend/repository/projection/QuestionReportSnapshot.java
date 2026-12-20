package com.whoisthegambleking.backend.repository.projection;

import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import java.time.Instant;
import java.util.UUID;

/** Scalar row from the same statement as its page total. */
public record QuestionReportSnapshot(UUID id, UUID playerId, UUID sessionId, int questionNumber,
        UUID questionVersionId, String description, QuestionReportStatus status,
        Instant createdAt, Instant reviewedAt, long revision) {}

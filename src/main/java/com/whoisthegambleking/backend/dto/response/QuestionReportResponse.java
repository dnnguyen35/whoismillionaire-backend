package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import java.time.Instant;
import java.util.UUID;

public record QuestionReportResponse(UUID id, UUID sessionId, int questionNumber,
        String description, QuestionReportStatus status, Instant createdAt,
        Instant reviewedAt) {}

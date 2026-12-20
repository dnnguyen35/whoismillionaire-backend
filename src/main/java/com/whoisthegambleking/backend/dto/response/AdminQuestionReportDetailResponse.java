package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import java.time.Instant;
import java.util.UUID;

public record AdminQuestionReportDetailResponse(UUID id, UUID playerId, UUID sessionId,
        int questionNumber, UUID questionVersionId, QuestionReportStatus status,
        Instant createdAt, Instant reviewedAt, long revision,
        String description, String reviewNote, UUID reviewerPlayerId,
        ReportedQuestionResponse question) {}

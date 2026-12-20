package com.whoisthegambleking.backend.dto.response;

import java.util.Map;

/** Historical moderation content; never part of an owner response. */
public record ReportedQuestionResponse(String sourceId, int version, String question,
        Map<String, String> options, String correctAnswer, String explanation) {}

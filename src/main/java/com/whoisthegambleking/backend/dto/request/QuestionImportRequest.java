package com.whoisthegambleking.backend.dto.request;

import java.util.Map;

public record QuestionImportRequest(
        String id, Integer tier, Integer difficulty, String category, String subcategory,
        String region, String question, Map<String, String> options,
        String correctAnswer, String explanation, String conceptKey) {
}

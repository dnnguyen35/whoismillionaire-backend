package com.whoisthegambleking.backend.dto.response;

import java.util.UUID;

/** Accepted advice, without an answer key or correctness flag. */
public record ExpertSuggestionResponse(UUID advisorId, UUID responseId, String suggestedOption, String contentText) {}

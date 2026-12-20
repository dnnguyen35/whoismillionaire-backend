package com.whoisthegambleking.backend.repository.projection;

import java.util.UUID;

/** Sensitive internal evaluation data. Never map into an unrevealed HTTP question. */
public record GameAnswerKey(int questionNumber, UUID questionVersionId, String correctOption, String explanation) {
    @Override
    public String toString() {
        return "GameAnswerKey[questionNumber=" + questionNumber + ", questionVersionId=" + questionVersionId + "]";
    }
}

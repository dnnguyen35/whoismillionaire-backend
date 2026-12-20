package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import java.time.Instant;
import java.util.UUID;

/** Revealed result of one owned final answer; never used for an unanswered question. */
public record GameAnswerResponse(UUID sessionId, int questionNumber, boolean timerEnabled,
        String selectedOption, String correctOption, GameAnswerOutcome outcome, long score, long guaranteedScore,
        GameSessionPhase phase, boolean won, Instant answerStartedAt, Instant expiresAt, Instant answeredAt,
        String explanation) {}

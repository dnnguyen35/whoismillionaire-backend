package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import java.time.Instant;
import java.util.UUID;

/** Owned terminal metadata; never includes question content or unrevealed answers. */
public record GameSessionResultResponse(UUID sessionId, UUID ruleSetId, GameMode mode, boolean timerEnabled,
        GameSessionResult result, boolean won, Integer questionNumber, long score, long guaranteedScore,
        Instant createdAt, Instant lastAnsweredAt, Instant finishedAt) {}

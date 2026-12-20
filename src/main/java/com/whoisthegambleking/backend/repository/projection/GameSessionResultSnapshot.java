package com.whoisthegambleking.backend.repository.projection;

import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import java.time.Instant;
import java.util.UUID;

/** Owned finished-session metadata only; no question bank, answer key or entity relation. */
public record GameSessionResultSnapshot(UUID sessionId, UUID ruleSetId, GameMode mode, boolean timerEnabled,
        GameSessionResult result, Integer questionNumber, long score, long guaranteedScore,
        Instant createdAt, Instant lastAnsweredAt, Instant finishedAt) {}

package com.whoisthegambleking.backend.repository.projection;

import java.util.UUID;

/** Finalized owned CHALLENGE aggregates, kept separate by immutable rule and timing. */
public record PlayerAchievementSnapshot(UUID ruleSetId, int questionCount, boolean timerEnabled,
        long completedCount, long winCount, long bestScore) {}

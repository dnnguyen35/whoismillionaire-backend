package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameLifeline;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record GameLifelineAvailabilityResponse(UUID sessionId, UUID ruleSetId, boolean timerEnabled,
        GameSessionPhase phase, Integer questionNumber, Instant serverTime, Instant expiresAt,
        List<LifelineState> lifelines) {
    public record LifelineState(GameLifeline type, boolean used, boolean unlocked, boolean eligible,
                                int unlockQuestionNumber) {}
}

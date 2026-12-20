package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameSessionPhase;
import java.time.Instant;
import java.util.UUID;

public record GamePresentationResponse(UUID sessionId, UUID ruleSetId, boolean timerEnabled,
        GameSessionPhase phase, Integer questionNumber, Instant presentedAt, Instant presentationExpiresAt,
        Instant answerStartedAt, Instant expiresAt, GameQuestionResponse question, FiftyFiftyStateResponse fiftyFifty,
        AudienceStateResponse audience, PhoneFriendStateResponse phoneFriend, ExpertPanelStateResponse expertPanel) {}

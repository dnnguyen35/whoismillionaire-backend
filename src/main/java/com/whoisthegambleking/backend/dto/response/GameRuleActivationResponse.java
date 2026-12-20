package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameMode;
import java.time.Instant;
import java.util.UUID;

public record GameRuleActivationResponse(GameMode mode, UUID ruleSetId, long revision, Instant activatedAt) {}

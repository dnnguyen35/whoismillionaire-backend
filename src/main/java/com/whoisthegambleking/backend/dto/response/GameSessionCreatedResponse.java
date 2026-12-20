package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameMode;
import java.time.Instant;
import java.util.UUID;

/** Creation metadata only; never contains saved questions or their answers. */
public record GameSessionCreatedResponse(UUID sessionId, GameMode mode, UUID ruleSetId,
                                         boolean timerEnabled, int questionCount, Instant createdAt) {}

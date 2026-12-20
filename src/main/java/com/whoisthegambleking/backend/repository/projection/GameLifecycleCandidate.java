package com.whoisthegambleking.backend.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Discovery metadata only; the reconciler rechecks saved state under player/session locks. */
public record GameLifecycleCandidate(UUID sessionId, UUID playerId, Instant dueAt) {}

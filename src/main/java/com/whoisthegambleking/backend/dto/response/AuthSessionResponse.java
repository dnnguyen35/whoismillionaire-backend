package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.PrincipalType;
import java.time.Instant;
import java.util.UUID;

public record AuthSessionResponse(UUID authSessionId, PrincipalType principalType, Instant createdAt,
                                  Instant expiresAt, Instant revokedAt, boolean current) {}

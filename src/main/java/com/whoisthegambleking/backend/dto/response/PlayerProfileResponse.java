package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AvatarCode;

import java.time.Instant;
import java.util.UUID;

public record PlayerProfileResponse(UUID playerId, String nickname, AvatarCode avatarCode,
                                    Instant createdAt, Instant updatedAt) {}

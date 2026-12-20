package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.AvatarCode;
import java.time.Instant;
import java.util.UUID;

public record LeaderboardEntryResponse(long rank, UUID playerId, String nickname, AvatarCode avatarCode,
        long score, Instant finishedAt) {}

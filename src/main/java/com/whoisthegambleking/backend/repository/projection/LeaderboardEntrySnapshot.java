package com.whoisthegambleking.backend.repository.projection;

import com.whoisthegambleking.backend.enums.AvatarCode;
import java.time.Instant;
import java.util.UUID;

/** Internal ranked metadata. Session ID is a tie-break identity, never a public leaderboard field. */
public record LeaderboardEntrySnapshot(UUID sessionId, long rank, UUID playerId, String nickname,
        AvatarCode avatarCode, long score, Instant finishedAt) {}

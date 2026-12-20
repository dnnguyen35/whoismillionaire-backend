package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;
import java.util.UUID;

public record AuthenticationResponse(PlayerProfileResponse player, UUID authSessionId, Instant sessionExpiresAt,
                            String accessToken, Instant accessTokenExpiresAt) {
    @Override
    public String toString() {
        return "AuthenticationResponse[authSessionId=" + authSessionId + ", accessToken=[REDACTED]]";
    }
}

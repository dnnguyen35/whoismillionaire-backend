package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;

public record AccessTokenResponse(String accessToken, Instant expiresAt) {
    @Override
    public String toString() {
        return "AccessTokenResponse[accessToken=[REDACTED], expiresAt=" + expiresAt + "]";
    }
}

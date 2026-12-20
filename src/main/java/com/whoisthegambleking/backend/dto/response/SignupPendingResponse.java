package com.whoisthegambleking.backend.dto.response;

import java.time.Instant;

public record SignupPendingResponse(Instant expiresAt, Instant resendAt) {}

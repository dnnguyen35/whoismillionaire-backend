package com.whoisthegambleking.backend.dto.request;

import com.whoisthegambleking.backend.enums.AvatarCode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PlayerProfileUpdateRequest(
        @NotNull @Size(max = 256) String nickname,
        @NotNull AvatarCode avatarCode
) {}

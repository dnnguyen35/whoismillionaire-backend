package com.whoisthegambleking.backend.dto.request;

import com.whoisthegambleking.backend.enums.AvatarCode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RegistrationRequest(@NotNull @Size(max = 512) String email,
                                  @NotNull @Size(max = 256) String password,
                                  @NotNull @Size(max = 256) String nickname,
                                  AvatarCode avatarCode) {
    @Override
    public String toString() { return "RegistrationRequest[credentials=[REDACTED]]"; }
}

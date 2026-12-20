package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PasswordResetRequest(@NotNull @Size(max = 43) String token,
                                    @NotNull @Size(max = 256) String newPassword) {
    @Override public String toString() { return "PasswordResetRequest[credentials=[REDACTED]]"; }
}

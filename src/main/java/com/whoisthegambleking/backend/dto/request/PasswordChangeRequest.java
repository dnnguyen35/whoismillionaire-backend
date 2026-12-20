package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PasswordChangeRequest(@NotNull @Size(max = 256) String currentPassword,
                                    @NotNull @Size(max = 256) String newPassword) {
    @Override public String toString() { return "PasswordChangeRequest[credentials=[REDACTED]]"; }
}

package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PasswordForgotRequest(@NotNull @Size(max = 512) String email) {
    @Override public String toString() { return "PasswordForgotRequest[details=[REDACTED]]"; }
}

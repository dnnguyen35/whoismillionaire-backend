package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record GuestUpgradeRequest(@NotNull @Size(max = 512) String email,
                                  @NotNull @Size(max = 256) String password) {
    @Override
    public String toString() { return "GuestUpgradeRequest[credentials=[REDACTED]]"; }
}

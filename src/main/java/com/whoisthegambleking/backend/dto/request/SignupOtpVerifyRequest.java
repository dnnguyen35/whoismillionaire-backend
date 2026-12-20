package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record SignupOtpVerifyRequest(@NotNull @Pattern(regexp = "[0-9]{6}") String otp) {
    @Override public String toString() { return "SignupOtpVerifyRequest[credentials=[REDACTED]]"; }
}

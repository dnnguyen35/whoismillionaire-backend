package com.whoisthegambleking.backend.dto.request;

import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record AdvisorContentRequest(@NotNull UUID advisorId, @NotNull UUID questionVersionId,
                                    @NotNull AdvisorResponseRole role,
                                    @NotNull @Pattern(regexp = "[ABCD]") String suggestedOption,
                                    @NotBlank @Size(max = 4000) String contentText) {
}

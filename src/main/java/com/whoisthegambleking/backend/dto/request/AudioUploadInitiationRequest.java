package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record AudioUploadInitiationRequest(@NotNull UUID advisorResponseId, @NotNull UUID requestId) {}

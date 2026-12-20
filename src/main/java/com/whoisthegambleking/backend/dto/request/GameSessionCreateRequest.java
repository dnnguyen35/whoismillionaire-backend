package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Null timing uses the immutable rule's configured default. */
public record GameSessionCreateRequest(@NotNull UUID requestId, Boolean timerEnabled) {}

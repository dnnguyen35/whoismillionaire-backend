package com.whoisthegambleking.backend.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.UUID;

public record GameRuleActivationRequest(@NotNull UUID ruleSetId, @NotNull @PositiveOrZero Long expectedRevision) {}

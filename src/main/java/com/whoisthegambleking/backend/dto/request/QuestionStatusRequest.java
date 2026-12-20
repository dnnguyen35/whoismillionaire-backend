package com.whoisthegambleking.backend.dto.request;

import com.whoisthegambleking.backend.enums.QuestionStatus;
import jakarta.validation.constraints.NotNull;

public record QuestionStatusRequest(@NotNull QuestionStatus status) {
}

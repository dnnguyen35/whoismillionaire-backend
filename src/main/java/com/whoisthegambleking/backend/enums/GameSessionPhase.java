package com.whoisthegambleking.backend.enums;

public enum GameSessionPhase {
    CREATED,
    PRESENTING,
    QUESTION_ACTIVE,
    BETWEEN_QUESTIONS,
    FINISHED;

    public boolean allowsStop() {
        return this == QUESTION_ACTIVE || this == BETWEEN_QUESTIONS;
    }
}

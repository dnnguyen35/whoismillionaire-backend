package com.whoisthegambleking.backend.enums;

public enum RateLimitOperation {
    GUEST("guest"), REGISTER("register"), LOGIN("login"), REFRESH("refresh"), PASSWORD_RESET("password-reset"), QUESTION_REPORT("report");

    private final String key;

    RateLimitOperation(String key) { this.key = key; }

    public String getKey() { return key; }
}

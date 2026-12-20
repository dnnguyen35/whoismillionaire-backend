package com.whoisthegambleking.backend.dto.response;

public record CsrfResponse(String token, String headerName) {
    @Override
    public String toString() {
        return "CsrfResponse[token=[REDACTED], headerName=" + headerName + "]";
    }
}

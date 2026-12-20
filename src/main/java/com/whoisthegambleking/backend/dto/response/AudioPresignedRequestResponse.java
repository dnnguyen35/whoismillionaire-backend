package com.whoisthegambleking.backend.dto.response;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record AudioPresignedRequestResponse(URI url, Map<String, List<String>> headers, Instant expiresAt) {
    public AudioPresignedRequestResponse {
        headers = headers.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                entry -> List.copyOf(entry.getValue())));
    }

    @Override public String toString() {
        return "AudioPresignedRequestResponse[url=[REDACTED], headers=[REDACTED], expiresAt=" + expiresAt + "]";
    }
}

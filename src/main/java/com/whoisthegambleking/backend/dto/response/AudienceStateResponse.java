package com.whoisthegambleking.backend.dto.response;

import java.util.Map;

/** Percentages belong only to the exact question currently displayed. */
public record AudienceStateResponse(boolean used, Map<String, Integer> percentages) {}

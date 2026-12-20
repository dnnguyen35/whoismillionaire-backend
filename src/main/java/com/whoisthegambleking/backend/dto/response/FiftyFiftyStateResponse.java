package com.whoisthegambleking.backend.dto.response;

import java.util.List;

/** Current state: consumption is per run; eliminated labels are scoped to the current frozen question. */
public record FiftyFiftyStateResponse(boolean used, List<String> eliminatedOptions) {}

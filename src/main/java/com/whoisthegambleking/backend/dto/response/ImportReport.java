package com.whoisthegambleking.backend.dto.response;

import java.util.List;

public record ImportReport(boolean preview, boolean applied, int total, int created,
                           int updated, int skipped, List<ImportError> errors) {
    public record ImportError(int index, String sourceId, String field, String message) {}
}

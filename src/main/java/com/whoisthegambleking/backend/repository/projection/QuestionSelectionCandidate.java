package com.whoisthegambleking.backend.repository.projection;

import java.util.UUID;

/** Internal metadata projection, never a game HTTP response. */
public record QuestionSelectionCandidate(long questionId, UUID versionId, int tier, int difficulty,
                                         long subcategoryId, String conceptKey) {}

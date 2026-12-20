package com.whoisthegambleking.backend.repository.projection;

import java.util.UUID;

/** Only saved identity, never question text or the answer key. */
public record QuestionReportEncounter(UUID commandId, UUID questionVersionId) {}

package com.whoisthegambleking.backend.repository.projection;

import java.util.UUID;

/** Internal current-question projection, not an HTTP response or the answer-bearing entity. */
public record GameCurrentQuestion(int questionNumber, UUID questionVersionId, int tier, int difficulty,
                                  String questionText, String optionA, String optionB, String optionC, String optionD) {}

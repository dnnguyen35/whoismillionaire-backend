package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.repository.QuestionSelectionRepository;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QuestionSelectionServiceTest {
    private final GameRuleRepository rules = mock(GameRuleRepository.class);
    private final QuestionSelectionRepository candidates = mock(QuestionSelectionRepository.class);
    private final QuestionSelectionService service = new QuestionSelectionService(rules, candidates,
            new QuestionSelectionPlanner(new Random(42)));
    private final UUID id = new UUID(0, 1);

    private void error(UUID ruleId, ErrorCode expected) {
        var failure = catchThrowableOfType(AppException.class, () -> service.select(ruleId));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(expected);
        assertThat(failure.getMessage()).isEqualTo(expected.getMessage());
    }

    @Test void rejectsNullIdBeforeReadingAnyRepository() {
        error(null, ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(rules, candidates);
    }

    @Test void missingSavedRuleDoesNotLoadCandidates() {
        when(rules.findById(id)).thenReturn(Optional.empty());
        error(id, ErrorCode.GAME_RULE_NOT_FOUND);
        verifyNoInteractions(candidates);
    }

    @Test void rejectsOverflowSentinelRatherThanSelectingFromTruncatedPool() {
        var request = new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false)), 10, 86400, true, true, true);
        when(rules.findById(id)).thenReturn(Optional.of(new GameRuleSet(request, Instant.EPOCH)));
        var candidate = new QuestionSelectionCandidate(1, id, 1, 1, 1, "concept");
        when(candidates.findCurrentActiveCandidates(QuestionSelectionPlanner.MAX_CANDIDATES))
                .thenReturn(Collections.nCopies(QuestionSelectionPlanner.MAX_CANDIDATES + 1, candidate));
        error(id, ErrorCode.QUESTION_SELECTION_UNAVAILABLE);
    }

    @Test void incompleteSavedTiersFailAsInternalErrorBeforeLoadingCandidates() {
        var rule = mock(GameRuleSet.class);
        when(rule.getTiers()).thenReturn(List.of());
        when(rules.findById(id)).thenReturn(Optional.of(rule));
        error(id, ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(candidates);
    }

    @Test void inconsistentSavedQuestionTotalFailsBeforeLoadingCandidates() {
        var request = new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, false)),
                10, 86400, true, true, true);
        when(rules.findById(id)).thenReturn(Optional.of(new GameRuleSet(request, Instant.EPOCH)));
        error(id, ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(candidates);
    }
}

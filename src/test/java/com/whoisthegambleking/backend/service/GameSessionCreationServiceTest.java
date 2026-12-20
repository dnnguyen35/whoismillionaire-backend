package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.GameSessionQuestion;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameSessionMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.repository.QuestionSelectionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mapstruct.factory.Mappers;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GameSessionCreationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameRuleActivationRepository activations = mock(GameRuleActivationRepository.class);
    private final QuestionSelectionService selection = mock(QuestionSelectionService.class);
    private final QuestionSelectionRepository questions = mock(QuestionSelectionRepository.class);
    private final GameRuleActivation activation = mock(GameRuleActivation.class);
    private final Player player = new Player("Player", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(3600));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final UUID request = new UUID(0, 1);
    private final List<QuestionSelectionCandidate> candidates = List.of(new QuestionSelectionCandidate(
            1, new UUID(0, 2), 1, 1, 1, "fixture"));
    private GameRuleSet rules;

    private GameSessionCreationService service(Clock clock) {
        return new GameSessionCreationService(identities, families, credentials, games, activations, selection, questions, clock,
                Mappers.getMapper(GameSessionMapper.class));
    }
    private GameSessionCreationService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }

    private GameRuleSet definition(boolean timed, boolean untimed, boolean defaultTimer) {
        return new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false)), 10, 86400, timed, untimed, defaultTimer), NOW);
    }

    @BeforeEach void eligibleCreation() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.of(activation));
        useRules(definition(true, true, true));
        when(questions.lockCurrentActiveCandidates(List.of(1L))).thenReturn(candidates);
    }

    private void useRules(GameRuleSet value) {
        rules = value;
        when(activation.getRuleSet()).thenReturn(rules);
        when(selection.select(rules.getId())).thenReturn(candidates);
    }

    private void error(Runnable action, ErrorCode expected) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(expected);
        assertThat(failure.getMessage()).isEqualTo(expected.getMessage());
        verify(games, never()).insert(any());
    }

    static Stream<Arguments> timingChoices() {
        return Stream.of(Arguments.of(null, true, true), Arguments.of(null, false, false),
                Arguments.of(true, false, true), Arguments.of(false, true, false));
    }

    @ParameterizedTest @MethodSource("timingChoices")
    void savesRuleDefaultOrExplicitSupportedOverrideAndServerCreatedIdentity(Boolean requested, boolean defaultTimer, boolean expected) {
        useRules(definition(true, true, defaultTimer));
        UUID result = service().create(principal, request, requested);
        var capture = ArgumentCaptor.forClass(GameSession.class); verify(games).insert(capture.capture());
        var saved = capture.getValue();
        assertThat(result).isEqualTo(saved.getId());
        assertThat(result.version()).isEqualTo(7);
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getPlayer()).isSameAs(player);
        assertThat(saved.getActivePlayerId()).isEqualTo(player.getId());
        assertThat(saved.getRuleSet()).isSameAs(rules);
        assertThat(saved.isTimerEnabled()).isEqualTo(expected);
        assertThat(saved.getCreateRequestId()).isEqualTo(request);
        assertThat(saved.getQuestions()).extracting(GameSessionQuestion::getQuestionVersionId).containsExactly(candidates.getFirst().versionId());
        verify(games).flush();
    }

    @Test void missingRequestIdDoesNotReadOrWrite() {
        error(() -> service().create(principal, null, null), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, families, credentials, games, activations, selection, questions);
    }

    @Test void identityRejectionHappensBeforeAnyReplayLookup() {
        when(identities.lock(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        error(() -> service().create(null, request, true), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(families, credentials, games, activations, selection, questions);
    }

    @Test void lockedAccountIsDeniedBeforeReadingReplayOrFamily() {
        var account = new Account("fixture@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
        player.linkAccount(account, NOW); ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
        error(() -> service().create(principal, request, true), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, games, activations, selection, questions);
    }

    @ParameterizedTest @ValueSource(strings = {"not-owned", "missing-locked", "wrong-kind", "revoked"})
    void invalidCurrentFamilyCannotReadAnExistingReplay(String scenario) {
        switch (scenario) {
            case "not-owned" -> when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
            case "missing-locked" -> when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
            case "wrong-kind" -> ReflectionTestUtils.setField(family, "principalType", PrincipalType.ACCOUNT);
            case "revoked" -> family.revoke(NOW);
            default -> throw new AssertionError(scenario);
        }
        error(() -> service().create(principal, request, true), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, activations, selection, questions);
        if (scenario.equals("not-owned")) verifyNoInteractions(credentials);
    }

    @Test void expiryAtExactlyNowRejectsBeforeReplay() {
        error(() -> service(Clock.fixed(family.getExpiresAt(), ZoneOffset.UTC)).create(principal, request, true), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, activations, selection, questions);
    }

    @Test void replayUsesOriginalRuleDefaultAndReturnsSavedIdBeforeActiveRuleOrCatalogChecks() {
        var original = definition(true, true, false);
        var saved = new GameSession(player, original, false, request, candidates, NOW);
        ReflectionTestUtils.setField(saved, "activePlayerId", null);
        when(games.findByCreateRequestIdAndPlayerId(request, player.getId())).thenReturn(Optional.of(saved));
        assertThat(service().create(principal, request, null)).isEqualTo(saved.getId());
        verify(games, never()).findActiveByPlayerId(any());
        verify(games, never()).insert(any());
        verifyNoInteractions(activations, selection, questions);
    }

    @Test void replayWithDifferentEffectiveTimingIsAConflictWithoutRedrawing() {
        var saved = new GameSession(player, rules, true, request, candidates, NOW);
        when(games.findByCreateRequestIdAndPlayerId(request, player.getId())).thenReturn(Optional.of(saved));
        error(() -> service().create(principal, request, false), ErrorCode.REQUEST_ID_CONFLICT);
        verifyNoInteractions(activations, selection, questions);
    }

    @Test void differentRequestCannotCreateASecondActiveRun() {
        when(games.findActiveByPlayerId(player.getId())).thenReturn(Optional.of(new GameSession(player, rules, true, new UUID(0, 3), candidates, NOW)));
        error(() -> service().create(principal, request, false), ErrorCode.ACTIVE_GAME_SESSION_EXISTS);
        verifyNoInteractions(activations, selection, questions);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void missingModeMetadataAndUnconfiguredRuleHaveDistinctSafeErrors(boolean metadataExists) {
        if (metadataExists) when(activation.getRuleSet()).thenReturn(null);
        else when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.empty());
        error(() -> service().create(principal, request, true), metadataExists ? ErrorCode.GAME_RULE_UNAVAILABLE : ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(selection, questions);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void unsupportedExplicitChoiceDoesNotSilentlySwitchToSupportedDefault(boolean timed) {
        useRules(definition(!timed, timed, !timed));
        error(() -> service().create(principal, request, timed), ErrorCode.GAME_TIMER_NOT_SUPPORTED);
        verifyNoInteractions(selection, questions);
    }

    @ParameterizedTest @EnumSource(value = ErrorCode.class, names = {"INSUFFICIENT_QUESTIONS", "QUESTION_SELECTION_UNAVAILABLE"})
    void preservesSelectionShortageVersusBudgetErrorWithoutAnyInsert(ErrorCode reason) {
        when(selection.select(rules.getId())).thenThrow(new AppException(reason));
        error(() -> service().create(principal, request, true), reason);
        verifyNoInteractions(questions);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void changedCurrentSelectionCannotBePersistedEvenWhenItsSizeIsUnchanged(boolean disappeared) {
        when(questions.lockCurrentActiveCandidates(List.of(1L))).thenReturn(disappeared ? List.of() : List.of(
                new QuestionSelectionCandidate(1, new UUID(0, 3), 1, 1, 1, "fixture")));
        error(() -> service().create(principal, request, true), ErrorCode.CONCURRENT_MODIFICATION);
    }

    @Test void familyExpiryDuringSelectionWaitIsRecheckedAtFinalServerCreationTime() {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).create(principal, request, true), ErrorCode.UNAUTHENTICATED);
        verify(questions).lockCurrentActiveCandidates(List.of(1L));
    }
}

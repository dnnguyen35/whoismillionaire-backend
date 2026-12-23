package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GameExpertPanelUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.ExpertPanelMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameExpertPanelUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExpertPanelServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameFiftyFiftyUseRepository fifties = mock(GameFiftyFiftyUseRepository.class);
    private final AdvisorRepository advisors = mock(AdvisorRepository.class);
    private final AdvisorResponseRepository responses = mock(AdvisorResponseRepository.class);
    private final Advisor advisor = new Advisor("First expert", NOW);
    private AdvisorResponse content;
    private AdvisorResponse second;
    private AdvisorResponse third;
    private final Advisor secondAdvisor = new Advisor("Second expert", NOW);
    private final Advisor thirdAdvisor = new Advisor("Third expert", NOW);
    private final ExpertPanelOptionService options = mock(ExpertPanelOptionService.class);

    private List<AdvisorResponse> panel() { return List.of(content, second, third); }

    private void panelOption(String option) {
        content = content(option);
        second = content(secondAdvisor, option);
        third = content(thirdAdvisor, option);
    }
    private final GamePresentationCommandRepository commands = mock(GamePresentationCommandRepository.class);
    private final GameExpertPanelUseRepository uses = mock(GameExpertPanelUseRepository.class);
    private final ExpertPanelSelectionService selection = mock(ExpertPanelSelectionService.class);
    private final GameAnswerRepository answers = mock(GameAnswerRepository.class);
    private final ExpertPanelMapper mapper = Mappers.getMapper(ExpertPanelMapper.class);
    private final Player player = new Player("Fifty guest", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(300000));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final UUID request = new UUID(0, 2);
    private final UUID version = new UUID(0, 11);
    private GameSession game;

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(selection.selectCorrectAnswers(1)).thenReturn(List.of(true, true, true));
        when(options.selectSuggestedOptions(any(), any(), any())).thenReturn(List.of("B", "B", "B"));
        panelOption("B");
        when(responses.findExpertPanelCandidates(any(), any(), any())).thenAnswer(invocation -> panel());
        when(responses.lockCurrent(any())).thenAnswer(invocation -> panel().stream().filter(r -> r.getId().equals(invocation.getArgument(0))).findFirst());
        when(advisors.lockCurrent(any())).thenAnswer(invocation -> List.of(advisor, secondAdvisor, thirdAdvisor).stream()
                .filter(a -> a.getId().equals(invocation.getArgument(0))).findFirst());
        active(true);
    }

    private void active(boolean timed) {
        var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true), NOW);
        game = new GameSession(player, rules, timed, new UUID(0, 1), List.of(
                new QuestionSelectionCandidate(1, version, 1, 1, 1, "first"),
                new QuestionSelectionCandidate(2, new UUID(0, 12), 1, 2, 1, "second")), NOW);
        game.present(1, NOW, NOW.plusSeconds(10));
        game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(32) : null);
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
        when(games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), player.getId()))
                .thenReturn(Optional.of(new GameAnswerKey(1, version, "B", "Hidden explanation")));
        when(games.findQuestionByNumberAndPlayerId(game.getId(), player.getId(), 1))
                .thenReturn(Optional.of(new GameCurrentQuestion(1, version, 1, 1, "Saved question", "A", "B", "C", "D")));
    }

    private ExpertPanelService service(Instant now) { return service(Clock.fixed(now, ZoneOffset.UTC)); }

    private void fixedActive(boolean timed, int number) {
        var scores = List.of(200L, 400L, 600L, 1000L, 2000L, 3000L, 6000L, 10000L,
                14000L, 22000L, 30000L, 40000L, 60000L, 85000L, 150000L);
        var definition = new GameRuleRequest(List.of(new GameRuleRequest.Tier(5, 30),
                new GameRuleRequest.Tier(5, 45), new GameRuleRequest.Tier(5, 60)),
                IntStream.rangeClosed(1, 15).mapToObj(index ->
                        new GameRuleRequest.Level(scores.get(index - 1), index == 5 || index == 10)).toList(),
                10, 86400, true, true, false);
        var rules = new GameRuleSet(definition, NOW, FixedChallengeRuleService.SYSTEM_KEY);
        var selected = IntStream.rangeClosed(1, 15).mapToObj(index -> {
            int tier = (index - 1) / 5 + 1;
            return new QuestionSelectionCandidate(index, index == number ? version : new UUID(1, index),
                    tier, (tier - 1) * 3 + 1, index, "fixed." + index);
        }).toList();
        game = new GameSession(player, rules, timed, new UUID(0, 1), selected, NOW);
        // Arrange the saved active question; HTTP tests cover actual sequential progression.
        game.present(number, NOW, NOW.plusSeconds(10));
        game.startAnswering(NOW, timed ? NOW.plusSeconds(30) : null);
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
    }

    @ParameterizedTest @CsvSource({"1,true", "5,true", "5,false"})
    void fixedRuleRejectsEarlyUseBeforeAnyContentDrawOrDeadlineExtension(int number, boolean timed) {
        fixedActive(timed, number);
        var deadline = game.getExpiresAt();
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, number), ErrorCode.GAME_LIFELINE_LOCKED);
        assertThat(game.getExpiresAt()).isEqualTo(deadline);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getCurrentQuestionNumber()).isEqualTo(number);
        verifyNoInteractions(selection, options, responses, advisors, fifties);
        verify(games, never()).findCurrentAnswerKeyByIdAndPlayerId(any(), any());
    }

    @Test
    void acceptedEarlyFixedRuleReceiptStillReplaysBeforeTheNewUnlockCheck() {
        fixedActive(true, 1);
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        game.extendExpertPanelDeadline();
        var receipt = GamePresentationCommand.expertPanel(game, request, use);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        when(responses.findById(any())).thenAnswer(invocation -> panel().stream()
                .filter(response -> response.getId().equals(invocation.getArgument(0))).findFirst());
        var result = service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1);
        assertThat(result).isEqualTo(mapper.toResponse(use, panel(), receipt));
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(90));
        verifyNoInteractions(selection, options, advisors, fifties);
        verify(uses, never()).insert(any());
        verify(commands, never()).insert(any());
    }

    private ExpertPanelService service(Clock clock) {
        var reconciliation = new GameReconciliationService(mock(LoginIdentityRepository.class), games, answers,
                new GameTimingService(), new GameScoringService(), clock);
        return new ExpertPanelService(identities, families, credentials, games, commands, uses, fifties, advisors, responses, selection, options,
                mapper, reconciliation, clock);
    }

    private void error(Runnable action, ErrorCode expected) {
        var error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).isNotNull(); assertThat(error.getErrorCode()).isEqualTo(expected);
        verify(uses, never()).insert(any()); verify(commands, never()).insert(any());
    }

    private AdvisorResponse content(String option) { return content(advisor, option); }

    private AdvisorResponse content(Advisor character, String option) {
        var versionEntity = mock(QuestionVersion.class);
        when(versionEntity.getId()).thenReturn(version);
        var response = new AdvisorResponse(character, versionEntity, AdvisorResponseRole.ASK_EXPERTS,
                option, "Approved suggestion " + option, NOW);
        response.approve(new Account("review@example.test", "hash", AccountRole.ADMIN, NOW), NOW);
        return response;
    }

    private void presenting() {
        ReflectionTestUtils.setField(game, "phase", GameSessionPhase.PRESENTING);
        ReflectionTestUtils.setField(game, "answerStartedAt", null);
        ReflectionTestUtils.setField(game, "expiresAt", null);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void acceptedUsePersistsSuggestionAndAddsSixtySecondsOnlyForTimedPlay(boolean timed) {
        active(timed);
        Instant at = timed ? NOW.plusNanos(5123456789L) : NOW.plusSeconds(172800);
        var result = service(at).use(principal, game.getId(), request, 1);
        assertThat(result.sessionId()).isEqualTo(game.getId());
        assertThat(result.questionVersionId()).isEqualTo(version);
        assertThat(result.experts()).hasSize(3).extracting(e -> e.advisorId())
                .containsExactly(advisor.getId(), secondAdvisor.getId(), thirdAdvisor.getId());
        assertThat(result.experts().getFirst().advisorId()).isEqualTo(advisor.getId());
        assertThat(result.experts().getFirst().responseId()).isEqualTo(content.getId());
        assertThat(result.experts().getFirst().suggestedOption()).isEqualTo("B");
        assertThat(result.experts().getFirst().contentText()).isEqualTo("Approved suggestion B");
        assertThat(result.usedAt()).isEqualTo(at.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(92) : null);
        assertThat(game.getExpiresAt()).isEqualTo(result.expiresAt());
        assertThat(game.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(game.getScore()).isZero();
        var use = ArgumentCaptor.forClass(GameExpertPanelUse.class); verify(uses).insert(use.capture());
        assertThat(use.getValue().getId().version()).isEqualTo(7);
        assertThat(use.getValue().getId().getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
        var receipt = ArgumentCaptor.forClass(GamePresentationCommand.class); verify(commands).insert(receipt.capture());
        assertThat(receipt.getValue().getExpertPanelId()).isEqualTo(use.getValue().getId());
        assertThat(receipt.getValue().getExpiresAt()).isEqualTo(result.expiresAt());
    }

    @Test void afterFiftyFiftyOnlyRemainingLabelsArePassedToSelection() {
        var fifty = new GameFiftyFiftyUse(game, version, List.of("A", "D"), NOW.plusSeconds(3));
        when(fifties.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(fifty));
        when(options.selectSuggestedOptions(List.of(true, true, true), "B", List.of("A", "D")))
                .thenReturn(List.of("C", "C", "C"));
        panelOption("C");
        var result = service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1);
        assertThat(result.experts().getFirst().suggestedOption()).isEqualTo("C");
        assertThat(result.experts().getFirst().contentText()).isEqualTo("Approved suggestion C");
    }

    @Test void replayAfterFinishAndContentDisableKeepsOriginalSuggestionAndDeadlineWithoutNewDraw() {
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        game.extendExpertPanelDeadline();
        var receipt = GamePresentationCommand.expertPanel(game, request, use);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        when(responses.findById(any())).thenAnswer(invocation -> panel().stream()
                .filter(r -> r.getId().equals(invocation.getArgument(0))).findFirst());
        content.disable(NOW.plusSeconds(4)); advisor.changeEnabled(false, NOW.plusSeconds(4));
        game.applyAnswer(new GameAnswer(game, "C", "B", GameAnswerOutcome.WRONG, 0, 0, false, NOW.plusSeconds(5)));
        var result = service(NOW.plusSeconds(200)).use(principal, game.getId(), request, 1);
        assertThat(result).isEqualTo(mapper.toResponse(use, panel(), receipt));
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(92));
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        verifyNoInteractions(selection, advisors, fifties);
        verify(uses, never()).insert(any());
    }

    @ParameterizedTest @ValueSource(strings = {"action", "question"})
    void replayPayloadConflictIsRejectedBeforeAnyContentAccess(String change) {
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        var receipt = change.equals("action")
                ? new GamePresentationCommand(game, request, GamePresentationAction.START_ANSWERING, NOW.plusSeconds(3))
                : GamePresentationCommand.expertPanel(game, request, use);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, change.equals("question") ? 2 : 1),
                ErrorCode.REQUEST_ID_CONFLICT);
        verifyNoInteractions(responses, selection);
    }

    @Test void newRequestCannotConsumeTwice() {
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
        verifyNoInteractions(selection, responses);
    }

    @Test void noEligibleContentDoesNotExtendOrConsumeOrReroll() {
        when(responses.findExpertPanelCandidates(any(), any(), any())).thenReturn(List.of());
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
        verify(selection).selectCorrectAnswers(1);
        verify(options).selectSuggestedOptions(List.of(true, true, true), "B", List.of());
        verifyNoInteractions(advisors);
    }

    @ParameterizedTest @ValueSource(strings = {"disabledAdvisor", "disabledContent", "draft", "futureContent", "futureAdvisor"})
    void freshlyLockedIneligibleContentRejectsWithoutExtension(String changed) {
        if (changed.equals("disabledAdvisor")) advisor.changeEnabled(false, NOW.plusSeconds(1));
        if (changed.equals("disabledContent")) third.disable(NOW.plusSeconds(1));
        if (changed.equals("draft")) ReflectionTestUtils.setField(content, "status", AdvisorResponseStatus.DRAFT);
        if (changed.equals("futureContent")) ReflectionTestUtils.setField(content, "approvedAt", NOW.plusSeconds(6));
        if (changed.equals("futureAdvisor")) advisor.changeEnabled(true, NOW.plusSeconds(6));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
    }

    @ParameterizedTest @ValueSource(strings = {"advisor", "response"})
    void missingLockedContentRejectsWithoutExtension(String missing) {
        if (missing.equals("advisor")) when(advisors.lockCurrent(any())).thenReturn(Optional.empty());
        else when(responses.lockCurrent(any())).thenReturn(Optional.empty());
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "family", "backward"})
    void timeAndAuthenticationAreRecheckedAfterContentLockWait(String boundary) {
        var clock = mock(Clock.class);
        Instant fresh = boundary.equals("family") ? family.getExpiresAt()
                : boundary.equals("backward") ? NOW.plusSeconds(4) : NOW.plusSeconds(32);
        when(clock.instant()).thenReturn(NOW.plusSeconds(5), NOW.plusSeconds(5), fresh);
        error(() -> service(clock).use(principal, game.getId(), request, 1), boundary.equals("family")
                ? ErrorCode.UNAUTHENTICATED : boundary.equals("backward") ? ErrorCode.INTERNAL_ERROR : ErrorCode.GAME_ANSWER_EXPIRED);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
    }

    @Test void earlyPresentationRejectsAndDuePresentationUsesOriginalActivationPlusExtension() {
        presenting();
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        var result = service(NOW.plusSeconds(10)).use(principal, game.getId(), request, 1);
        assertThat(game.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(100));
    }

    @Test void originalExactExpiryCannotBeRescuedByExtension() {
        error(() -> service(NOW.plusSeconds(32)).use(principal, game.getId(), request, 1), ErrorCode.GAME_ANSWER_EXPIRED);
        verifyNoInteractions(selection, responses);
    }

    @ParameterizedTest @ValueSource(strings = {"key", "question", "version"})
    void corruptSavedMetadataRejectsBeforeSelection(String bad) {
        if (bad.equals("key")) when(games.findCurrentAnswerKeyByIdAndPlayerId(any(), any())).thenReturn(Optional.empty());
        else when(games.findQuestionByNumberAndPlayerId(any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(bad.equals("question") ? Optional.empty() : Optional.of(new GameCurrentQuestion(1, new UUID(0, 999), 1, 1, "Q", "A", "B", "C", "D")));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(selection, responses);
    }

    @Test void malformedInputAndForeignGameFailBeforeContent() {
        error(() -> service(NOW).use(principal, null, request, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).use(principal, game.getId(), null, 1), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).use(principal, game.getId(), request, 101), ErrorCode.INVALID_REQUEST);
        error(() -> service(NOW).use(principal, new UUID(0, 999), request, 1), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(selection, responses, uses);
    }

    @Test void revokedFamilyDeniesBeforeReceipts() {
        family.revoke(NOW.plusSeconds(1));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, commands, uses, selection);
    }

    @Test void lockedAccountDeniesBeforeFamilyAndReceipts() {
        var account = new Account("locked@example.test", "hash", AccountRole.PLAYER, NOW);
        account.changeStatus(AccountStatus.LOCKED, NOW); player.linkAccount(account, NOW);
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, games, commands);
    }
    @ParameterizedTest @ValueSource(strings = {"missing", "identity", "future"})
    void corruptOrFutureSavedOutcomeCannotBeReplayed(String bad) {
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        var receipt = GamePresentationCommand.expertPanel(game, request, use);
        when(commands.findBySessionIdAndRequestId(game.getId(), request)).thenReturn(Optional.of(receipt));
        var stored = bad.equals("identity") ? new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3)) : use;
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId()))
                .thenReturn(bad.equals("missing") ? Optional.empty() : Optional.of(stored));
        error(() -> service(bad.equals("future") ? NOW.plusSeconds(2) : NOW.plusSeconds(5))
                .use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(selection, responses);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "binding"})
    void missingOrMismatchedImmutableResponseCannotBeReplayed(String bad) {
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        when(commands.findBySessionIdAndRequestId(game.getId(), request))
                .thenReturn(Optional.of(GamePresentationCommand.expertPanel(game, request, use)));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        var storedResponse = bad.equals("missing") ? null : content("C");
        when(responses.findById(content.getId())).thenReturn(Optional.ofNullable(storedResponse));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(selection, advisors);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "kind"})
    void missingOrWrongTypeFamilyRejectsBeforeGameAccess(String bad) {
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(bad.equals("missing") ? Optional.empty()
                : Optional.of(new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(300))));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, commands, responses, selection);
    }

    @Test void wrongCurrentQuestionAndFinishedRunRejectNewCommands() {
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 2), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        game.applyAnswer(new GameAnswer(game, "C", "B", GameAnswerOutcome.WRONG, 0, 0, false, NOW.plusSeconds(4)));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        verifyNoInteractions(selection, responses);
    }

    @Test void completeAssignmentFindsDistinctPanelWhenGreedySelectionWouldFail() {
        var onlyWrong = content(advisor, "A");
        when(options.selectSuggestedOptions(any(), any(), any())).thenReturn(List.of("B", "B", "A"));
        when(responses.findExpertPanelCandidates(version, "A", NOW.plusSeconds(5))).thenReturn(List.of(onlyWrong));
        when(responses.lockCurrent(onlyWrong.getId())).thenReturn(Optional.of(onlyWrong));
        var result = service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1);
        assertThat(result.experts()).extracting(e -> e.advisorId())
                .containsExactly(secondAdvisor.getId(), thirdAdvisor.getId(), advisor.getId());
        assertThat(result.experts()).extracting(e -> e.suggestedOption()).containsExactly("B", "B", "A");
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(92));
        var order = org.mockito.Mockito.inOrder(advisors, responses);
        for (var id : List.of(advisor.getId(), secondAdvisor.getId(), thirdAdvisor.getId()).stream().sorted().toList()) {
            order.verify(advisors).lockCurrent(id);
        }
        for (var id : List.of(second.getId(), third.getId(), onlyWrong.getId()).stream().sorted().toList()) {
            order.verify(responses).lockCurrent(id);
        }
    }

    @Test void twoEligibleAdvisorsCannotFillThreePositionsOrConsumeTheLifeline() {
        when(responses.findExpertPanelCandidates(any(), any(), any())).thenReturn(List.of(content, second));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
        verifyNoInteractions(advisors);
        verify(selection).selectCorrectAnswers(1);
    }

    @Test void newUseRejectsClockBeforeLatestOtherHelpReceiptBeforeDrawing() {
        when(commands.findLatestRecordedAtBySessionId(game.getId())).thenReturn(Optional.of(NOW.plusSeconds(6)));
        error(() -> service(NOW.plusSeconds(5)).use(principal, game.getId(), request, 1), ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(selection, options, responses);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
    }

    @Test void currentOutcomeWithoutOriginalReceiptFailsWithoutChangingGame() {
        var use = new GameExpertPanelUse(game, version, panel(), NOW.plusSeconds(3));
        when(uses.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(use));
        error(() -> service(NOW.plusSeconds(5)).currentLocked(game, NOW.plusSeconds(5)), ErrorCode.INTERNAL_ERROR);
        assertThat(game.getExpiresAt()).isEqualTo(NOW.plusSeconds(32));
        verifyNoInteractions(selection, responses);
    }

}

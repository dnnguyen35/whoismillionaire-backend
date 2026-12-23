package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.GameExpertPanelUse;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GamePhoneFriendUse;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameLifeline;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameScoreBasis;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameRuleMapper;
import com.whoisthegambleking.backend.mapper.PlayerGameRuleMapperImpl;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GameExpertPanelUseRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePhoneFriendUseRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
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
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlayerGameRuleServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameRuleActivationRepository activations = mock(GameRuleActivationRepository.class);
    private final GameRuleRepository rules = mock(GameRuleRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GameFiftyFiftyUseRepository fiftyFifty = mock(GameFiftyFiftyUseRepository.class);
    private final GameAudienceUseRepository audience = mock(GameAudienceUseRepository.class);
    private final GamePhoneFriendUseRepository phone = mock(GamePhoneFriendUseRepository.class);
    private final GameExpertPanelUseRepository experts = mock(GameExpertPanelUseRepository.class);
    private final GameReconciliationService reconciliation = mock(GameReconciliationService.class);
    private final Player player = new Player("Guest", AvatarCode.AVATAR_01, NOW);
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
    private final GameRuleRequest definition = new GameRuleRequest(List.of(new GameRuleRequest.Tier(5, 30),
            new GameRuleRequest.Tier(5, 45), new GameRuleRequest.Tier(5, 60)),
            IntStream.rangeClosed(1, 15).mapToObj(n -> new GameRuleRequest.Level(n * 200L, n == 5 || n == 10)).toList(),
            10, 86400, true, true, false);
    private GameRuleSet fixed;
    private GameSession game;

    @BeforeEach void ownedGuest() {
        fixed = new GameRuleSet(definition, NOW, FixedChallengeRuleService.SYSTEM_KEY);
        game = game(fixed);
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(games.lockCurrentByIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(game));
        when(activations.findCurrentRuleSetId(GameMode.CHALLENGE)).thenReturn(Optional.of(fixed.getId()));
        when(rules.findById(fixed.getId())).thenReturn(Optional.of(fixed));
    }

    private GameSession game(GameRuleSet rule) {
        return new GameSession(player, rule, false, new UUID(0, 1), IntStream.rangeClosed(1, 15)
                .mapToObj(n -> new QuestionSelectionCandidate(n, new UUID(0, n), (n - 1) / 5 + 1, 1, n, "concept" + n)).toList(), NOW);
    }

    private PlayerGameRuleService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }

    private PlayerGameRuleService service(Clock clock) {
        return new PlayerGameRuleService(identities, families, credentials, activations, rules, games,
                fiftyFifty, audience, phone, experts, reconciliation,
                new PlayerGameRuleMapperImpl(Mappers.getMapper(GameRuleMapper.class)), clock);
    }

    @Test void previewExposesRuleLadderTimingPayoutsAndFourLifelineDefinitions() {
        var result = service().current(principal);
        assertThat(result.rules().ruleSetId()).isEqualTo(fixed.getId());
        assertThat(result.rules().levels()).hasSize(15).filteredOn(l -> l.guaranteed())
                .extracting(l -> l.questionNumber()).containsExactly(5, 10);
        assertThat(result.rules().tiers()).extracting(t -> t.answerSeconds()).containsExactly(30, 45, 60);
        assertThat(result.rules().defaultTimerEnabled()).isFalse();
        assertThat(result.payouts().correctAnswer()).isEqualTo(GameScoreBasis.LEVEL_TOTAL);
        assertThat(result.payouts().stop()).isEqualTo(GameScoreBasis.CURRENT_SCORE);
        assertThat(List.of(result.payouts().wrongAnswer(), result.payouts().timeout(), result.payouts().abandon(),
                result.payouts().inactivity())).containsOnly(GameScoreBasis.GUARANTEED_SCORE);
        assertThat(result.lifelines()).extracting(l -> l.type()).containsExactly(GameLifeline.values());
        assertThat(result.lifelines()).allSatisfy(l -> assertThat(l.maxUses()).isEqualTo(1));
        assertThat(result.lifelines()).extracting(l -> l.unlockQuestionNumber()).containsExactly(1, 1, 1, 6);
        assertThat(result.lifelines()).extracting(l -> l.timedExtensionSeconds()).containsExactly(0, 0, 30, 60);
        assertThat(result.lifelines()).extracting(l -> l.advisorCount()).containsExactly(0, 0, 1, 3);
        verifyNoInteractions(games, reconciliation, fiftyFifty, audience, phone, experts);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void previewReportsMissingActivationOrRule(boolean missingActivation) {
        if (missingActivation) when(activations.findCurrentRuleSetId(GameMode.CHALLENGE)).thenReturn(Optional.empty());
        else when(rules.findById(fixed.getId())).thenReturn(Optional.empty());
        assertThat(catchThrowableOfType(AppException.class, () -> service().current(principal)).getErrorCode())
                .isEqualTo(missingActivation ? ErrorCode.GAME_RULE_UNAVAILABLE : ErrorCode.GAME_RULE_NOT_FOUND);
    }

    @Test void savedLegacyRulesNeverReadOrSubstituteTheCurrentActivation() {
        var legacy = game(new GameRuleSet(definition, NOW.minusSeconds(1)));
        when(games.lockCurrentByIdAndPlayerId(legacy.getId(), player.getId())).thenReturn(Optional.of(legacy));
        var result = service().saved(principal, legacy.getId());
        assertThat(result.rules().ruleSetId()).isEqualTo(legacy.getRuleSet().getId()).isNotEqualTo(fixed.getId());
        assertThat(result.lifelines()).allSatisfy(l -> assertThat(l.unlockQuestionNumber()).isEqualTo(1));
        verifyNoInteractions(activations, rules, reconciliation, fiftyFifty, audience, phone, experts);
    }

    @ParameterizedTest @CsvSource({
            "0,CREATED,0,false,false", "5,QUESTION_ACTIVE,0,false,false",
            "5,BETWEEN_QUESTIONS,1000,true,false", "6,PRESENTING,1000,true,false",
            "6,QUESTION_ACTIVE,1000,true,true", "6,FINISHED,1000,true,false"
    })
    void expertsProjectTheSavedMilestoneAndCurrentPhase(int number, GameSessionPhase phase, long guarantee,
            boolean unlocked, boolean eligible) {
        ReflectionTestUtils.setField(game, "currentQuestionNumber", number == 0 ? null : number);
        ReflectionTestUtils.setField(game, "phase", phase);
        ReflectionTestUtils.setField(game, "guaranteedScore", guarantee);
        var result = service().lifelines(principal, game.getId());
        var expert = result.lifelines().get(3);
        assertThat(expert.type()).isEqualTo(GameLifeline.ASK_EXPERTS);
        assertThat(expert.used()).isFalse();
        assertThat(expert.unlocked()).isEqualTo(unlocked);
        assertThat(expert.eligible()).isEqualTo(eligible);
        assertThat(result.ruleSetId()).isEqualTo(fixed.getId());
        assertThat(result.serverTime()).isEqualTo(NOW);
        assertThat(result.expiresAt()).isNull();
    }

    @Test void persistedUsesStayUsedAndIneligibleWithoutGeneratingAnyNewOutcome() {
        ReflectionTestUtils.setField(game, "phase", GameSessionPhase.QUESTION_ACTIVE);
        ReflectionTestUtils.setField(game, "currentQuestionNumber", 6);
        when(fiftyFifty.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(mock(GameFiftyFiftyUse.class)));
        when(audience.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(mock(GameAudienceUse.class)));
        when(phone.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(mock(GamePhoneFriendUse.class)));
        when(experts.findBySessionIdAndPlayerId(game.getId(), player.getId())).thenReturn(Optional.of(mock(GameExpertPanelUse.class)));
        assertThat(service().lifelines(principal, game.getId()).lifelines()).allSatisfy(l -> {
            assertThat(l.used()).isTrue();
            assertThat(l.unlocked()).isTrue();
            assertThat(l.eligible()).isFalse();
        });
    }

    @Test void nullSessionFailsBeforeIdentityOrRuleAccess() {
        assertThat(catchThrowableOfType(AppException.class, () -> service().saved(principal, null)).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(identities, games, rules, activations);
    }

    @Test void missingOrForeignSessionIsConcealedBeforeRulesOrUsage() {
        UUID foreign = new UUID(0, 900);
        assertThat(catchThrowableOfType(AppException.class, () -> service().lifelines(principal, foreign)).getErrorCode())
                .isEqualTo(ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(rules, activations, reconciliation, fiftyFifty, audience, phone, experts);
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "missingLocked", "wrongType", "revoked", "expired", "expiredAfterWait"})
    void familyIsRevalidatedIncludingAfterWaitingForTheGameLock(String failure) {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        switch (failure) {
            case "missing" -> when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
            case "missingLocked" -> when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
            case "wrongType" -> ReflectionTestUtils.setField(family, "principalType", PrincipalType.ACCOUNT);
            case "revoked" -> family.revoke(NOW);
            case "expired" -> clock = Clock.fixed(NOW.plusSeconds(60), ZoneOffset.UTC);
            case "expiredAfterWait" -> {
                clock = mock(Clock.class);
                when(clock.instant()).thenReturn(NOW, NOW.plusSeconds(60));
            }
            default -> throw new AssertionError("Unknown failure");
        }
        var service = service(clock);
        assertThat(catchThrowableOfType(AppException.class, () -> service.saved(principal, game.getId())).getErrorCode())
                .isEqualTo(ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(rules, activations, reconciliation, fiftyFifty, audience, phone, experts);
    }

    @Test void lockedLinkedAccountCannotReadPreviewOrOwnedMetadata() {
        var account = new Account("locked@example.test", "hash", AccountRole.PLAYER, NOW);
        ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
        player.linkAccount(account, NOW);
        assertThat(catchThrowableOfType(AppException.class, () -> service().current(principal)).getErrorCode())
                .isEqualTo(ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, games, rules, activations);
    }
}

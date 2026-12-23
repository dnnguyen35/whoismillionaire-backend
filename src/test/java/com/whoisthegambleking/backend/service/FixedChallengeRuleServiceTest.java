package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.entity.GameRuleLevel;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameRuleTier;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FixedChallengeRuleServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-22T04:00:00Z");
    @Mock private GameRuleRepository rules;
    @Mock private GameRuleActivationRepository activations;
    private final GameRuleActivation activation = BeanUtils.instantiateClass(GameRuleActivation.class);
    private FixedChallengeRuleService service;

    @BeforeEach
    void setUp() {
        service = new FixedChallengeRuleService(rules, activations, new GameRuleValidationService(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsTheAgreedValidatedDefinitionAndSelectsItUsingServerTime() {
        when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.of(activation));
        when(rules.findBySystemKey(FixedChallengeRuleService.SYSTEM_KEY)).thenReturn(Optional.empty());

        var id = service.initialize();
        var fixed = activation.getRuleSet();
        assertThat(fixed.getId()).isEqualTo(id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(fixed.getSystemKey()).isEqualTo(FixedChallengeRuleService.SYSTEM_KEY);
        assertThat(fixed.getCreatedAt()).isEqualTo(NOW);
        assertThat(activation.getActivatedAt()).isEqualTo(NOW);
        assertThat(fixed.getQuestionCount()).isEqualTo(15);
        assertThat(fixed.getLevels()).extracting(GameRuleLevel::getScore).containsExactly(
                200L, 400L, 600L, 1000L, 2000L, 3000L, 6000L, 10000L, 14000L, 22000L,
                30000L, 40000L, 60000L, 85000L, 150000L);
        assertThat(fixed.getLevels()).filteredOn(GameRuleLevel::isGuaranteed)
                .extracting(GameRuleLevel::getQuestionNumber).containsExactly(5, 10);
        assertThat(fixed.getTiers()).extracting(GameRuleTier::getQuestionCount).containsExactly(5, 5, 5);
        assertThat(fixed.getTiers()).extracting(GameRuleTier::getAnswerSeconds).containsExactly(30, 45, 60);
        assertThat(fixed.isTimedAllowed()).isTrue();
        assertThat(fixed.isUntimedAllowed()).isTrue();
        assertThat(fixed.isDefaultTimerEnabled()).isFalse();
        assertThat(fixed.getPresentationSeconds()).isEqualTo(10);
        assertThat(fixed.getInactivitySeconds()).isEqualTo(86400);
        assertThat(fixed.getMaxPerSubcategory()).isEqualTo(2);
        verify(rules).insert(fixed);
        verify(activations).flush();
    }

    @Test
    void alreadySelectedSystemRuleKeepsItsIdentityAndActivationTime() {
        var fixed = existingRule();
        var originalTime = NOW.minusSeconds(60);
        activation.activate(fixed, originalTime);
        when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.of(activation));
        when(rules.findBySystemKey(FixedChallengeRuleService.SYSTEM_KEY)).thenReturn(Optional.of(fixed));

        assertThat(service.initialize()).isEqualTo(fixed.getId());
        assertThat(activation.getActivatedAt()).isEqualTo(originalTime);
        verify(rules, never()).insert(any());
        verify(activations, never()).flush();
    }

    @Test
    void reselectsExistingSystemRuleWithoutCreatingAnotherVersion() {
        var fixed = existingRule();
        when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.of(activation));
        when(rules.findBySystemKey(FixedChallengeRuleService.SYSTEM_KEY)).thenReturn(Optional.of(fixed));

        assertThat(service.initialize()).isEqualTo(fixed.getId());
        assertThat(activation.getRuleSet()).isSameAs(fixed);
        assertThat(activation.getActivatedAt()).isEqualTo(NOW);
        verify(rules, never()).insert(any());
    }

    @Test
    void missingModeMetadataFailsWithoutCreatingAnUnselectedRule() {
        when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.empty());

        assertThatThrownBy(service::initialize).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR));
        verifyNoInteractions(rules);
    }

    private GameRuleSet existingRule() {
        return new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(200L, false)), 10, 86400, true, true, false),
                NOW.minusSeconds(60), FixedChallengeRuleService.SYSTEM_KEY);
    }
}

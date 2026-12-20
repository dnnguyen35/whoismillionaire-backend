package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameRuleActivationMapper;
import com.whoisthegambleking.backend.mapper.GameRuleMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GameRuleActivationServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private GameRuleVersionService versions;
    @Mock private AdminAuditLogRepository audits;
    @Mock private GameRuleActivationRepository activations;
    @Mock private GameRuleRepository rules;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Account account = new Account("root@example.test", "fixture-hash", AccountRole.ADMIN, now.minusSeconds(60));
    private final Player player = new Player("Admin", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(60));
    private final GameRuleActivation activation = BeanUtils.instantiateClass(GameRuleActivation.class);
    private final GameRuleRequest definition = new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
            new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)), List.of(new GameRuleRequest.Level(100L, false)),
            10, 86400, true, true, true);
    private final GameRuleSet target = new GameRuleSet(definition, now);

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.ADMIN);
    }
    private GameRuleAdministrationService service() {
        return new GameRuleAdministrationService(identities, sessions, versions, audits, Clock.fixed(now, ZoneOffset.UTC),
                activations, rules, Mappers.getMapper(GameRuleActivationMapper.class), Mappers.getMapper(GameRuleMapper.class));
    }
    private void error(Runnable action, ErrorCode code) {
        assertThat(catchThrowableOfType(AppException.class, action::run).getErrorCode()).isEqualTo(code);
    }

    @BeforeEach void validActorAndMode() {
        player.linkAccount(account, now.minusSeconds(60));
        ReflectionTestUtils.setField(activation, "mode", GameMode.CHALLENGE);
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        lenient().when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.of(activation));
        lenient().when(rules.findById(target.getId())).thenReturn(Optional.of(target));
    }

    @Test void firstActivationReturnsFlushedRevisionAndAuditsOnlySafeIdentifiers() {
        doAnswer(call -> { ReflectionTestUtils.setField(activation, "revision", 1L); return null; }).when(activations).flush();
        var result = service().activate(principal(), GameMode.CHALLENGE, target.getId(), 0L);
        assertThat(result.ruleSetId()).isEqualTo(target.getId());
        assertThat(result.mode()).isEqualTo(GameMode.CHALLENGE);
        assertThat(result.revision()).isEqualTo(1);
        assertThat(result.activatedAt()).isEqualTo(now);
        assertThat(activation.getRuleSet()).isSameAs(target);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(captured.capture());
        assertThat(ReflectionTestUtils.getField(captured.getValue(), "action")).isEqualTo("GAME_RULE_ACTIVATED");
        assertThat(ReflectionTestUtils.getField(captured.getValue(), "targetId")).isEqualTo(target.getId().toString());
        assertThat(ReflectionTestUtils.getField(captured.getValue(), "summary")).isEqualTo("Activated game rule version; previous=none");
    }

    @Test void replacementAuditsPreviousVersionAndDoesNotChangeItsDefinition() {
        var previous = new GameRuleSet(definition, now.minusSeconds(1));
        activation.activate(previous, now.minusSeconds(1)); ReflectionTestUtils.setField(activation, "revision", 1L);
        doAnswer(call -> { ReflectionTestUtils.setField(activation, "revision", 2L); return null; }).when(activations).flush();
        var result = service().activate(principal(), GameMode.CHALLENGE, target.getId(), 1L);
        assertThat(result.revision()).isEqualTo(2);
        assertThat(result.ruleSetId()).isEqualTo(target.getId());
        assertThat(previous.getLevels().getFirst().getScore()).isEqualTo(100L);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(captured.capture());
        assertThat(ReflectionTestUtils.getField(captured.getValue(), "summary"))
                .isEqualTo("Activated game rule version; previous=" + previous.getId());
    }

    @Test void sameCurrentVersionAndRevisionPreserveTimeAndDoNotAudit() {
        activation.activate(target, now.minusSeconds(1)); ReflectionTestUtils.setField(activation, "revision", 1L);
        var result = service().activate(principal(), GameMode.CHALLENGE, target.getId(), 1L);
        assertThat(result.revision()).isEqualTo(1);
        assertThat(result.activatedAt()).isEqualTo(now.minusSeconds(1));
        verifyNoInteractions(audits);
    }

    @Test void staleRevisionIsRejectedEvenWhenItNamesTheCurrentVersion() {
        activation.activate(target, now); ReflectionTestUtils.setField(activation, "revision", 1L);
        error(() -> service().activate(principal(), GameMode.CHALLENGE, target.getId(), 0L), ErrorCode.CONCURRENT_MODIFICATION);
        assertThat(activation.getRevision()).isEqualTo(1);
        assertThat(activation.getRuleSet()).isSameAs(target);
        verifyNoInteractions(rules, audits);
    }

    @Test void missingTargetCannotChangeThePointer() {
        when(rules.findById(target.getId())).thenReturn(Optional.empty());
        error(() -> service().activate(principal(), GameMode.CHALLENGE, target.getId(), 0L), ErrorCode.GAME_RULE_NOT_FOUND);
        assertThat(activation.getRuleSet()).isNull(); verifyNoInteractions(audits);
    }

    @Test void missingModeMetadataFailsClosedWithoutCreatingIt() {
        when(activations.lockCurrent(GameMode.CHALLENGE)).thenReturn(Optional.empty());
        error(() -> service().activate(principal(), GameMode.CHALLENGE, target.getId(), 0L), ErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(rules, audits);
    }

    @Test void omittedRevisionCannotBeTreatedAsFirstActivation() {
        error(() -> service().activate(principal(), GameMode.CHALLENGE, target.getId(), null), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(activations, rules, audits);
    }

    @Test void negativeRevisionCannotLockOrWriteActivationState() {
        error(() -> service().activate(principal(), GameMode.CHALLENGE, target.getId(), -1L), ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(activations, rules, audits);
    }

    @Test void unauthorizedActorIsRejectedBeforeModeOrRuleLookup() {
        error(() -> service().activate(null, GameMode.CHALLENGE, target.getId(), 0L), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(activations, rules, audits);
    }
}

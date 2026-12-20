package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameRuleActivationMapper;
import com.whoisthegambleking.backend.mapper.GameRuleMapper;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.enums.GameMode;
import org.mapstruct.factory.Mappers;
import org.springframework.beans.BeanUtils;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.junit.jupiter.params.provider.CsvSource;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GameRuleAdministrationServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private GameRuleVersionService versions;
    @Mock private AdminAuditLogRepository audits;
    @Mock private GameRuleActivationRepository activations;
    @Mock private GameRuleRepository rules;
    private final GameRuleActivationMapper mapper = Mappers.getMapper(GameRuleActivationMapper.class);
    private final GameRuleMapper ruleMapper = Mappers.getMapper(GameRuleMapper.class);
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Account actor = new Account("root@example.test", "fixture-hash", AccountRole.ADMIN, now.minusSeconds(60));
    private final Player player = new Player("Administrator", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));
    private final GameRuleRequest request = new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
            new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
            List.of(new GameRuleRequest.Level(100L, false)), 10, 86400, true, true, true);

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, actor.getId(), family.getId(), AccountRole.ADMIN);
    }

    private GameRuleAdministrationService service() {
        return new GameRuleAdministrationService(identities, sessions, versions, audits, Clock.fixed(now, ZoneOffset.UTC),
                activations, rules, mapper, ruleMapper);
    }

    @BeforeEach
    void currentAdmin() {
        player.linkAccount(actor, now.minusSeconds(60));
        // Eligibility cases stop at different points in this common valid fixture.
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
    }

    @Test
    void eligibleAdminCreatesVersionAndAuditIdentifiesActorAndReturnedVersionWithoutPayload() {
        var id = UuidCreator.getTimeOrderedEpoch(now);
        when(versions.create(request)).thenReturn(id);
        assertThat(service().create(principal(), request)).isEqualTo(id);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(captured.capture());
        var audit = captured.getValue();
        assertThat(ReflectionTestUtils.getField(audit, "actorId")).isEqualTo(player.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit, "action")).isEqualTo("GAME_RULE_CREATED");
        assertThat(ReflectionTestUtils.getField(audit, "targetId")).isEqualTo(id.toString());
        assertThat(ReflectionTestUtils.getField(audit, "summary")).isEqualTo("Created game rule version");
        assertThat(ReflectionTestUtils.getField(audit, "createdAt")).isEqualTo(now);
    }

    @ParameterizedTest
    @ValueSource(strings = {"anonymous", "guest", "missing-player", "unlinked-player", "different-account",
            "missing-account", "locked", "demoted", "foreign-family", "missing-family", "guest-family", "revoked", "expired"})
    void ineligibleActorCannotCreateVersionOrAudit(String scenario) {
        var principal = principal();
        switch (scenario) {
            case "anonymous" -> principal = null;
            case "guest" -> principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), AccountRole.PLAYER);
            case "missing-player" -> when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.empty());
            case "unlinked-player" -> ReflectionTestUtils.setField(player, "account", null);
            case "different-account" -> principal = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT,
                    UuidCreator.getTimeOrderedEpoch(now), family.getId(), AccountRole.ADMIN);
            case "missing-account" -> when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.empty());
            case "locked" -> actor.changeStatus(AccountStatus.LOCKED, now);
            case "demoted" -> ReflectionTestUtils.setField(actor, "role", AccountRole.PLAYER);
            case "foreign-family" -> when(sessions.findFamilyIds(player.getId())).thenReturn(List.of());
            case "missing-family" -> when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
            case "guest-family" -> ReflectionTestUtils.setField(family, "principalType", PrincipalType.GUEST);
            case "revoked" -> family.revoke(now);
            case "expired" -> ReflectionTestUtils.setField(family, "expiresAt", now);
            default -> throw new AssertionError(scenario);
        }
        var input = principal;
        var error = catchThrowableOfType(AppException.class, () -> service().create(input, request));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(versions, audits);
    }
    @Test
    void readsCompleteDefinitionAndSummaryPageWithoutCreatingVersionsOrAudit() {
        var version = new GameRuleSet(request, now);
        when(rules.findById(version.getId())).thenReturn(Optional.of(version));
        when(rules.findPage(0, 20)).thenReturn(new PageImpl<>(List.of(version), PageRequest.of(0, 20), 1));
        var detail = service().get(principal(), version.getId());
        assertThat(detail.ruleSetId()).isEqualTo(version.getId());
        assertThat(detail.levels()).singleElement().satisfies(level -> assertThat(level.score()).isEqualTo(100L));
        var page = service().list(principal(), 0, 20);
        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content()).singleElement().satisfies(summary -> {
            assertThat(summary.ruleSetId()).isEqualTo(version.getId());
            assertThat(summary.questionCount()).isEqualTo(1);
        });
        verifyNoInteractions(versions, audits);
    }

    @Test
    void missingVersionReadReturnsStableNotFoundWithoutWrites() {
        var id = UuidCreator.getTimeOrderedEpoch(now);
        when(rules.findById(id)).thenReturn(Optional.empty());
        var error = catchThrowableOfType(AppException.class, () -> service().get(principal(), id));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GAME_RULE_NOT_FOUND);
        verifyNoInteractions(versions, audits);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "10001,20", "0,0", "0,101"})
    void paginationBoundsRejectBeforeRuleQuery(int page, int size) {
        var error = catchThrowableOfType(AppException.class, () -> service().list(principal(), page, size));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILTER);
        verifyNoInteractions(rules, versions, audits);
    }

    @Test
    void readingInactiveModePreservesNullTargetAndExplicitZeroRevision() {
        var state = BeanUtils.instantiateClass(GameRuleActivation.class);
        ReflectionTestUtils.setField(state, "mode", GameMode.CHALLENGE);
        when(activations.findByMode(GameMode.CHALLENGE)).thenReturn(Optional.of(state));
        var result = service().getActivation(principal(), GameMode.CHALLENGE);
        assertThat(result.mode()).isEqualTo(GameMode.CHALLENGE);
        assertThat(result.ruleSetId()).isNull();
        assertThat(result.activatedAt()).isNull();
        assertThat(result.revision()).isZero();
        verifyNoInteractions(rules, versions, audits);
    }

}

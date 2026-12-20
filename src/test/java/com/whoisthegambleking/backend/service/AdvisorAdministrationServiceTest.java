package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdvisorMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdvisorAdministrationServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AdvisorRepository advisors;
    @Mock private AdminAuditLogRepository audits;
    private final AdvisorMapper mapper = Mappers.getMapper(AdvisorMapper.class);
    private final Instant now = Instant.parse("2026-12-08T04:00:00Z");
    private final Account actor = new Account("root@example.test", "fixture-hash", AccountRole.ADMIN, now.minusSeconds(60));
    private final Player player = new Player("Administrator", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, actor.getId(), family.getId(), AccountRole.ADMIN);
    }

    private AdvisorAdministrationService service() {
        return new AdvisorAdministrationService(identities, sessions, advisors, audits, mapper, Clock.fixed(now, ZoneOffset.UTC));
    }

    @BeforeEach
    void currentAdmin() {
        player.linkAccount(actor, now.minusSeconds(60));
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
    }

    @Test
    void createsNormalizedCharacterAtServerTimeWithSafeAudit() {
        when(advisors.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var result = service().create(principal(), "  Nhân vật tư vấn  ");
        assertThat(result.displayName()).isEqualTo("Nhân vật tư vấn");
        assertThat(result.enabled()).isTrue();
        assertThat(result.createdAt()).isEqualTo(now);
        assertThat(result.updatedAt()).isEqualTo(now);
        assertThat(result.revision()).isZero();
        assertThat(result.advisorId().version()).isEqualTo(7);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(audits).save(captured.capture());
        assertAudit(captured.getValue(), "ADVISOR_CREATED", result.advisorId(), "Created advisor");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"   ", "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"})
    void invalidNameCannotWrite(String name) {
        var error = catchThrowableOfType(AppException.class, () -> service().create(principal(), name));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(advisors, audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"anonymous", "guest", "missing-player", "unlinked-player", "different-account",
            "missing-account", "locked", "demoted", "foreign-family", "missing-family", "guest-family", "revoked", "expired"})
    void ineligibleActorCannotCreateAdvisorOrAudit(String scenario) {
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
        var error = catchThrowableOfType(AppException.class, () -> service().create(input, "Advisor"));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(advisors, audits);
    }

    @Test
    void readsDetailAndBoundedPageWithoutAudit() {
        var advisor = new Advisor("Advisor", now);
        when(advisors.findById(advisor.getId())).thenReturn(Optional.of(advisor));
        when(advisors.findPage(0, 20)).thenReturn(new PageImpl<>(List.of(advisor), PageRequest.of(0, 20), 1));
        var result = service().get(principal(), advisor.getId());
        assertThat(result.advisorId()).isEqualTo(advisor.getId());
        assertThat(result.displayName()).isEqualTo("Advisor");
        var page = service().list(principal(), 0, 20);
        assertThat(page.content()).containsExactly(result);
        assertThat(page.totalElements()).isEqualTo(1);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "10001,20", "0,0", "0,101"})
    void rejectsPaginationBoundsBeforeQuery(int page, int size) {
        var error = catchThrowableOfType(AppException.class, () -> service().list(principal(), page, size));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILTER);
        verifyNoInteractions(advisors, audits);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingDetailOrMutationReturnsStableError(boolean mutate) {
        var id = UuidCreator.getTimeOrderedEpoch(now);
        if (mutate) when(advisors.lockCurrent(id)).thenReturn(Optional.empty());
        else when(advisors.findById(id)).thenReturn(Optional.empty());
        var error = catchThrowableOfType(AppException.class, () -> {
            if (mutate) service().changeEnabled(principal(), id, false, 0L);
            else service().get(principal(), id);
        });
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ADVISOR_NOT_FOUND);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get-null", "id-null", "enabled-null", "revision-null", "revision-negative"})
    void malformedMutationAndDetailInputsFailBeforeAdvisorQuery(String scenario) {
        var id = UuidCreator.getTimeOrderedEpoch(now);
        var error = catchThrowableOfType(AppException.class, () -> {
            if (scenario.equals("get-null")) service().get(principal(), null);
            else service().changeEnabled(principal(), scenario.equals("id-null") ? null : id,
                    scenario.equals("enabled-null") ? null : false,
                    scenario.equals("revision-null") ? null : scenario.equals("revision-negative") ? -1L : 0L);
        });
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(advisors, audits);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void changesEnabledStateWithoutEditingIdentityOrName(boolean enabled) {
        var advisor = new Advisor("Preserved name", now.minusSeconds(10));
        if (enabled) advisor.changeEnabled(false, now.minusSeconds(5));
        when(advisors.lockCurrent(advisor.getId())).thenReturn(Optional.of(advisor));
        var result = service().changeEnabled(principal(), advisor.getId(), enabled, 0L);
        assertThat(result.enabled()).isEqualTo(enabled);
        assertThat(result.advisorId()).isEqualTo(advisor.getId());
        assertThat(result.displayName()).isEqualTo("Preserved name");
        assertThat(result.createdAt()).isEqualTo(now.minusSeconds(10));
        assertThat(result.updatedAt()).isEqualTo(now);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(audits).save(captured.capture());
        assertAudit(captured.getValue(), "ADVISOR_ENABLED_CHANGED", advisor.getId(), "Advisor enabled=" + enabled);
    }

    @Test
    void sameStateDoesNotChangeTimeOrAppendAudit() {
        var advisor = new Advisor("Advisor", now.minusSeconds(10));
        when(advisors.lockCurrent(advisor.getId())).thenReturn(Optional.of(advisor));
        var result = service().changeEnabled(principal(), advisor.getId(), true, 0L);
        assertThat(result.updatedAt()).isEqualTo(now.minusSeconds(10));
        assertThat(result.revision()).isZero();
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"stale-noop", "backwards-time", "family-expired-during-wait"})
    void rechecksRevisionAndTimeAfterAdvisorLock(String scenario) {
        var advisor = new Advisor("Advisor", scenario.equals("backwards-time") ? now.plusSeconds(1) : now.minusSeconds(10));
        when(advisors.lockCurrent(advisor.getId())).thenAnswer(call -> {
            if (scenario.equals("family-expired-during-wait")) ReflectionTestUtils.setField(family, "expiresAt", now);
            return Optional.of(advisor);
        });
        var error = catchThrowableOfType(AppException.class, () -> service().changeEnabled(principal(), advisor.getId(),
                true, scenario.equals("stale-noop") ? 1L : 0L));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("family-expired-during-wait") ? ErrorCode.FORBIDDEN : ErrorCode.CONCURRENT_MODIFICATION);
        assertThat(advisor.isEnabled()).isTrue();
        verifyNoInteractions(audits);
    }

    private void assertAudit(AdminAuditLog audit, String action, UUID target, String summary) {
        assertThat(ReflectionTestUtils.getField(audit, "actorId")).isEqualTo(player.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit, "action")).isEqualTo(action);
        assertThat(ReflectionTestUtils.getField(audit, "targetId")).isEqualTo(target.toString());
        assertThat(ReflectionTestUtils.getField(audit, "summary")).isEqualTo(summary);
        assertThat(ReflectionTestUtils.getField(audit, "createdAt")).isEqualTo(now);
    }
}

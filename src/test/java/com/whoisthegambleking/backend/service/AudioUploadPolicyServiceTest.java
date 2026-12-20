package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AudioUploadPolicyMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AudioUploadPolicyRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioUploadPolicyServiceTest {
    private static final long MIB = 1024 * 1024;
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AudioUploadPolicyRepository policies;
    @Mock private AdminAuditLogRepository audits;
    private final AudioUploadPolicyMapper mapper = Mappers.getMapper(AudioUploadPolicyMapper.class);
    private final Instant now = Instant.parse("2026-12-09T04:00:00Z");
    private final Account account = new Account("root@example.test","fixture-hash",AccountRole.ADMIN,now.minusSeconds(60));
    private final Player player = new Player("Administrator",AvatarCode.AVATAR_01,now.minusSeconds(60));
    private final AuthSession family = new AuthSession(player,PrincipalType.ACCOUNT,now.minusSeconds(60),now.plusSeconds(600));
    private final AudioStorageProperties properties = new AudioStorageProperties(false,null,null,null,null,40*MIB,
            Duration.ofMinutes(5),Duration.ofMinutes(1),Duration.ofSeconds(2),Duration.ofSeconds(5),Duration.ofSeconds(30),Duration.ofSeconds(30));

    private AudioUploadPolicyService service() {
        return new AudioUploadPolicyService(identities,sessions,policies,audits,mapper,properties,Clock.fixed(now,ZoneOffset.UTC));
    }

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,account.getId(),family.getId(),AccountRole.ADMIN);
    }

    @BeforeEach void admin() {
        player.linkAccount(account,now.minusSeconds(60));
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.of(family));
    }

    @Test void readsUnpersistedDefaultWithoutCreatingPolicyOrAudit() {
        when(policies.lockCurrent()).thenReturn(Optional.empty());
        var result = service().get(principal());
        assertThat(result.policyId()).isNull();
        assertThat(result.revision()).isZero();
        assertThat(result.maxUploadBytes()).isEqualTo(20*MIB);
        assertThat(result.serverMaxBytes()).isEqualTo(40*MIB);
        assertThat(result.createdAt()).isNull();
        assertThat(result.updatedAt()).isNull();
        verify(policies,never()).saveAndFlush(any());
        verifyNoInteractions(audits);
    }

    @Test void firstChangeAcceptsOneByteWithClockIdentityAndSafeAudit() {
        when(policies.lockCurrent()).thenReturn(Optional.empty());
        when(policies.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var result = service().change(principal(),1L,0L);
        assertThat(result.maxUploadBytes()).isEqualTo(1L);
        assertThat(result.serverMaxBytes()).isEqualTo(40*MIB);
        assertThat(result.createdAt()).isEqualTo(now);
        assertThat(result.updatedAt()).isEqualTo(now);
        assertThat(result.policyId().version()).isEqualTo(7);
        assertThat(result.policyId().getMostSignificantBits() >>> 16).isEqualTo(now.toEpochMilli());
        var inserted = ArgumentCaptor.forClass(AudioUploadPolicy.class);
        verify(policies).saveAndFlush(inserted.capture());
        assertThat(inserted.getValue().getCreatedByAccount()).isSameAs(account);
        assertThat(inserted.getValue().getUpdatedByAccount()).isSameAs(account);
        assertAudit(result.policyId(),20*MIB,1L);
    }

    @Test void existingChangeMayReachConfiguredCeilingAndPreservesCreation() {
        var policy = new AudioUploadPolicy(10*MIB,account,now.minusSeconds(10));
        ReflectionTestUtils.setField(policy,"revision",3L);
        when(policies.lockCurrent()).thenReturn(Optional.of(policy));
        var result = service().change(principal(),40*MIB,3L);
        assertThat(result.policyId()).isEqualTo(policy.getId());
        assertThat(result.maxUploadBytes()).isEqualTo(40*MIB);
        assertThat(result.createdAt()).isEqualTo(now.minusSeconds(10));
        assertThat(result.updatedAt()).isEqualTo(now);
        assertThat(policy.getUpdatedByAccount()).isSameAs(account);
        assertAudit(policy.getId(),10*MIB,40*MIB);
        verify(policies,never()).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void equivalentChangePreservesTimeAndRevisionWithoutCreatingAnything(boolean persisted) {
        var policy = new AudioUploadPolicy(20*MIB,account,now.minusSeconds(10));
        when(policies.lockCurrent()).thenReturn(persisted ? Optional.of(policy) : Optional.empty());
        var result = service().change(principal(),20*MIB,0L);
        assertThat(result.maxUploadBytes()).isEqualTo(20*MIB);
        assertThat(result.revision()).isZero();
        assertThat(result.updatedAt()).isEqualTo(persisted ? now.minusSeconds(10) : null);
        assertThat(result.policyId()).isEqualTo(persisted ? policy.getId() : null);
        verify(policies,never()).saveAndFlush(any());
        verify(policies,never()).flush();
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @ValueSource(strings={"null-limit","null-revision","negative-revision","nonpositive-limit","above-ceiling"})
    void invalidPayloadFailsBeforePolicyQuery(String scenario) {
        Long bytes = scenario.equals("null-limit") ? null : scenario.equals("nonpositive-limit") ? 0L
                : scenario.equals("above-ceiling") ? 40*MIB+1 : 10*MIB;
        Long revision = scenario.equals("null-revision") ? null : scenario.equals("negative-revision") ? -1L : 0L;
        var error = catchThrowableOfType(AppException.class,() -> service().change(principal(),bytes,revision));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("nonpositive-limit") || scenario.equals("above-ceiling")
                ? ErrorCode.VALIDATION_ERROR : ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(policies,audits);
    }

    @ParameterizedTest
    @ValueSource(strings={"stale-noop","backwards-time","family-expired-during-lock","family-expired-during-insert"})
    void revisionAndClockEligibilityAreCheckedBeforeNoopAndAfterWaits(String scenario) {
        var policy = new AudioUploadPolicy(20*MIB,account,scenario.equals("backwards-time") ? now.plusSeconds(1) : now.minusSeconds(10));
        boolean insert = scenario.equals("family-expired-during-insert");
        when(policies.lockCurrent()).thenAnswer(call -> {
            if (scenario.equals("family-expired-during-lock")) ReflectionTestUtils.setField(family,"expiresAt",now);
            return insert ? Optional.empty() : Optional.of(policy);
        });
        if (insert) when(policies.saveAndFlush(any())).thenAnswer(call -> {
            ReflectionTestUtils.setField(family,"expiresAt",now); return call.getArgument(0);
        });
        var error = catchThrowableOfType(AppException.class,() -> service().change(principal(),insert ? 10*MIB : 20*MIB,
                scenario.equals("stale-noop") ? 1L : 0L));
        assertThat(error.getErrorCode()).isEqualTo(scenario.startsWith("family-expired") ? ErrorCode.FORBIDDEN : ErrorCode.CONCURRENT_MODIFICATION);
        assertThat(policy.getMaxUploadBytes()).isEqualTo(20*MIB);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest @ValueSource(strings={"23505","23503"})
    void onlyUniqueInsertConflictsBecomeConcurrentModification(String state) {
        when(policies.lockCurrent()).thenReturn(Optional.empty());
        var failure = new DataIntegrityViolationException("safe fixture",new SQLException("fixture",state));
        when(policies.saveAndFlush(any())).thenThrow(failure);
        if (state.equals("23505")) {
            var error = catchThrowableOfType(AppException.class,() -> service().change(principal(),10*MIB,0L));
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
            assertThat(error.getCause()).isNull();
        } else assertThatThrownBy(() -> service().change(principal(),10*MIB,0L)).isSameAs(failure);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @ValueSource(strings={"anonymous","guest","missing-player","unlinked-player","different-account","missing-account",
            "locked","demoted","foreign-family","missing-family","guest-family","revoked","expired"})
    void freshPersistedAdminAuthorizationPrecedesPolicyAccess(String scenario) {
        var principal = principal();
        switch (scenario) {
            case "anonymous" -> principal=null;
            case "guest" -> principal=new PlayerPrincipal(player.getId(),PrincipalType.GUEST,null,family.getId(),AccountRole.PLAYER);
            case "missing-player" -> when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.empty());
            case "unlinked-player" -> ReflectionTestUtils.setField(player,"account",null);
            case "different-account" -> principal=new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,UUID.randomUUID(),family.getId(),AccountRole.ADMIN);
            case "missing-account" -> when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.empty());
            case "locked" -> account.changeStatus(AccountStatus.LOCKED,now);
            case "demoted" -> ReflectionTestUtils.setField(account,"role",AccountRole.PLAYER);
            case "foreign-family" -> when(sessions.findFamilyIds(player.getId())).thenReturn(List.of());
            case "missing-family" -> when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.empty());
            case "guest-family" -> ReflectionTestUtils.setField(family,"principalType",PrincipalType.GUEST);
            case "revoked" -> family.revoke(now);
            case "expired" -> ReflectionTestUtils.setField(family,"expiresAt",now);
            default -> throw new AssertionError(scenario);
        }
        var input=principal;
        var error=catchThrowableOfType(AppException.class,() -> service().get(input));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(policies,audits);
    }

    private void assertAudit(UUID id,long oldBytes,long newBytes) {
        var captured=ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(captured.capture());
        var audit=captured.getValue();
        assertThat(ReflectionTestUtils.getField(audit,"actorId")).isEqualTo(player.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit,"action")).isEqualTo("AUDIO_UPLOAD_LIMIT_CHANGED");
        assertThat(ReflectionTestUtils.getField(audit,"targetId")).isEqualTo(id.toString());
        assertThat(ReflectionTestUtils.getField(audit,"summary")).isEqualTo("Audio upload limit bytes: " + oldBytes + " -> " + newBytes);
        assertThat(ReflectionTestUtils.getField(audit,"createdAt")).isEqualTo(now);
    }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AccountAdministrationMapper;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountAdministrationServiceTest {
    @Mock private AccountRepository accounts;
    @Mock private PlayerRepository players;
    @Mock private AdminAuditLogRepository audits;
    @Mock private PasswordEncoder encoder;
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository tokens;
    @Mock private SessionManagementService sessions;
    @Mock private PasswordRecoveryService recovery;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    private final Account actor = new Account("root@example.test", "admin-hash", AccountRole.ADMIN, now.minusSeconds(60));
    private final Account target = new Account("member@example.test", "member-hash", AccountRole.PLAYER, now.minusSeconds(60));
    private final Player actorPlayer = new Player("Admin", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final Player targetPlayer = new Player("Member", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final AuthSession actorFamily = new AuthSession(actorPlayer, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));
    private final AuthSession targetFamily = new AuthSession(targetPlayer, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));

    private PlayerPrincipal principal() { return new PlayerPrincipal(actorPlayer.getId(), PrincipalType.ACCOUNT, actor.getId(), actorFamily.getId(), AccountRole.ADMIN); }
    private AccountAdministrationService service() {
        return new AccountAdministrationService(identities, tokens, sessions, recovery, audits,
                Mappers.getMapper(AccountAdministrationMapper.class), clock);
    }
    private AdminBootstrapService bootstrap() {
        return new AdminBootstrapService(accounts, players, audits, new CredentialValidator(), new PlayerProfileValidator(), encoder, clock);
    }
    private void currentIdentities() {
        actorPlayer.linkAccount(actor, now.minusSeconds(60)); targetPlayer.linkAccount(target, now.minusSeconds(60));
        when(identities.findPlayerIdByAccountId(target.getId())).thenReturn(Optional.of(targetPlayer.getId()));
        when(identities.lockCurrentPlayer(actorPlayer.getId())).thenReturn(Optional.of(actorPlayer));
        when(identities.lockCurrentPlayer(targetPlayer.getId())).thenReturn(Optional.of(targetPlayer));
        when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        when(identities.lockCurrentAccount(target.getId())).thenReturn(Optional.of(target));
    }
    private void currentFamily() {
        when(tokens.findFamilyIds(actorPlayer.getId())).thenReturn(List.of(actorFamily.getId()));
        when(tokens.lockCurrentFamily(actorFamily.getId(), actorPlayer.getId())).thenReturn(Optional.of(actorFamily));
    }

    @Test void explicitBootstrapCreatesLinkedAdminUsingSharedValidationAndClock() {
        when(accounts.saveAndFlush(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> call.getArgument(0));
        when(encoder.encode(" Bootstrap password fixture ")).thenReturn("encoded-hash");
        var id = bootstrap().bootstrap(" ROOT@EXAMPLE.TEST ", " Bootstrap password fixture ", "  Root   player ");
        var capturedAccount = ArgumentCaptor.forClass(Account.class);
        var capturedPlayer = ArgumentCaptor.forClass(Player.class);
        verify(accounts).saveAndFlush(capturedAccount.capture()); verify(players).save(capturedPlayer.capture());
        assertThat(capturedAccount.getValue().getId()).isEqualTo(id);
        assertThat(capturedAccount.getValue().getRole()).isEqualTo(AccountRole.ADMIN);
        assertThat(capturedAccount.getValue().getPasswordHash()).isEqualTo("encoded-hash");
        assertThat(capturedPlayer.getValue().getAccount()).isSameAs(capturedAccount.getValue());
        assertThat(capturedPlayer.getValue().getNickname()).isEqualTo("Root player");
        assertThat(capturedPlayer.getValue().getId().version()).isEqualTo(7);
    }

    @Test void bootstrapNeverPromotesExistingPlayer() {
        when(accounts.findByEmail(target.getEmail())).thenReturn(Optional.of(target));
        assertThatThrownBy(() -> bootstrap().bootstrap(target.getEmail(), " Bootstrap password fixture ", "Admin"))
                .isInstanceOf(AppException.class);
        assertThat(target.getRole()).isEqualTo(AccountRole.PLAYER);
        verifyNoInteractions(encoder, players, audits);
    }

    @Test void selfLockIsDeniedBeforeLockingAnyRecords() {
        assertThatThrownBy(() -> service().changeStatus(principal(), actor.getId(), AccountStatus.LOCKED)).isInstanceOf(AppException.class);
        verifyNoInteractions(identities, tokens, sessions, recovery, audits);
    }

    @Test void changedStatusRevokesTargetSessionsAndLeavesActorActive() {
        currentIdentities(); currentFamily();
        when(sessions.lockAll(targetPlayer.getId())).thenReturn(List.of(targetFamily));
        var result = service().changeStatus(principal(), target.getId(), AccountStatus.LOCKED);
        assertThat(result.status()).isEqualTo(AccountStatus.LOCKED);
        assertThat(target.getStatus()).isEqualTo(AccountStatus.LOCKED);
        assertThat(targetFamily.getRevokedAt()).isEqualTo(now);
        assertThat(actor.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(actorFamily.getRevokedAt()).isNull();
    }

    @Test void noOpStatusPreservesTimestampAndDoesNotCreateAuditOrRevokeSessions() {
        currentIdentities(); currentFamily();
        var result = service().changeStatus(principal(), target.getId(), AccountStatus.ACTIVE);
        assertThat(result.updatedAt()).isEqualTo(now.minusSeconds(60));
        verifyNoInteractions(audits, sessions, recovery);
    }

    @Test void persistedLockedAdministratorCannotActWithAnOldAdminToken() {
        currentIdentities(); ReflectionTestUtils.setField(actor, "status", AccountStatus.LOCKED);
        assertThatThrownBy(() -> service().changeStatus(principal(), target.getId(), AccountStatus.LOCKED)).isInstanceOf(AppException.class);
        assertThat(target.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        verifyNoInteractions(tokens, sessions, recovery, audits);
    }

    @Test void revokedActorSessionCannotChangeTarget() {
        currentIdentities(); currentFamily(); actorFamily.revoke(now.minusSeconds(1));
        assertThatThrownBy(() -> service().changeStatus(principal(), target.getId(), AccountStatus.LOCKED)).isInstanceOf(AppException.class);
        assertThat(target.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        verifyNoInteractions(sessions, recovery, audits);
    }
}

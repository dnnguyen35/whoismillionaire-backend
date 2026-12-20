package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class CurrentIdentityServiceTest {
    @Mock private LoginIdentityRepository identities;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Player player = new Player("Profile", AvatarCode.AVATAR_01, now);

    @Test void absentIdentityCannotAccessRepository() {
        assertThatThrownBy(() -> new CurrentIdentityService(identities).lock(null)).isInstanceOf(AppException.class);
        verifyNoInteractions(identities);
    }

    @Test void guestMayOwnGuestProfileButCannotUseAccountOnlyOperations() {
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        var principal = principal(PrincipalType.GUEST, null);
        var service = new CurrentIdentityService(identities);
        assertThat(service.lock(principal)).isSameAs(player);
        assertThatThrownBy(() -> service.lockActiveAccount(principal)).isInstanceOf(AppException.class);
        assertThat(player.getAccount()).isNull();
    }

    @Test void forgedAccountOnGuestIsDenied() {
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        assertThatThrownBy(() -> new CurrentIdentityService(identities).lock(principal(PrincipalType.ACCOUNT, UUID.randomUUID())))
                .isInstanceOf(AppException.class);
    }

    @Test void ownedActiveAccountPassesButForeignAccountAndOldGuestClaimsFail() {
        var account = account();
        var service = new CurrentIdentityService(identities);
        assertThat(service.lockActiveAccount(principal(PrincipalType.ACCOUNT, account.getId()))).isSameAs(player);
        assertThatThrownBy(() -> service.lock(principal(PrincipalType.ACCOUNT, UUID.randomUUID()))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.lock(principal(PrincipalType.GUEST, null))).isInstanceOf(AppException.class);
        assertThat(player.getAccount()).isSameAs(account);
    }

    @Test void lockedAccountCannotUseActiveAccountOperations() {
        var account = account();
        ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED);
        assertThatThrownBy(() -> new CurrentIdentityService(identities).lockActiveAccount(principal(PrincipalType.ACCOUNT, account.getId())))
                .isInstanceOf(AppException.class);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.LOCKED);
    }

    private Account account() {
        var account = new Account("member@example.test", "test-hash", AccountRole.PLAYER, now);
        player.linkAccount(account, now);
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
        return account;
    }

    private PlayerPrincipal principal(PrincipalType type, UUID accountId) {
        return new PlayerPrincipal(player.getId(), type, accountId, UUID.randomUUID(), AccountRole.PLAYER);
    }
}

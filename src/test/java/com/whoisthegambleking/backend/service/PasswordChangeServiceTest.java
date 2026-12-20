package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PasswordChangeServiceTest {
    @Mock private CurrentIdentityService identities;
    @Mock private SessionManagementService sessions;
    @Mock private PasswordEncoder encoder;
    @Mock private PasswordRecoveryService recovery;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Account account = new Account("member@example.test", "old-hash", AccountRole.PLAYER, now.minusSeconds(60));
    private final Player player = new Player("Member", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private AuthSession family;
    private PlayerPrincipal principal;
    private PasswordChangeService service;
    private static final String NEW = " New password fixture 123 ";

    @BeforeEach void setup() {
        player.linkAccount(account, now.minusSeconds(60));
        family = new AuthSession(player, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));
        principal = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.PLAYER);
        service = new PasswordChangeService(identities, sessions, new CredentialValidator(), encoder, Clock.fixed(now, ZoneOffset.UTC), recovery);
    }

    private void eligible() {
        when(identities.lockActiveAccount(principal)).thenReturn(player);
        when(sessions.lockAll(player.getId())).thenReturn(List.of(family));
    }

    @Test void verifiesExactOldPasswordThenChangesHashAndRevokesFamilies() {
        eligible();
        when(encoder.matches(" Old exact ", "old-hash")).thenReturn(true);
        when(encoder.encode(NEW)).thenReturn("new-hash");
        service.change(principal, " Old exact ", NEW);
        assertThat(account.getPasswordHash()).isEqualTo("new-hash");
        assertThat(account.getPasswordChangedAt()).isEqualTo(now);
        assertThat(family.getRevokedAt()).isEqualTo(now);
    }

    @Test void wrongOldPasswordLeavesAccountAndFamilyUntouched() {
        eligible();
        assertThatThrownBy(() -> service.change(principal, "wrong", NEW)).isInstanceOf(AppException.class);
        assertThat(account.getPasswordHash()).isEqualTo("old-hash");
        assertThat(family.getRevokedAt()).isNull();
    }

    @Test void revokedFamilyCannotChangePassword() {
        eligible(); family.revoke(now.minusSeconds(1));
        assertThatThrownBy(() -> service.change(principal, "old", NEW)).isInstanceOf(AppException.class);
        assertThat(account.getPasswordHash()).isEqualTo("old-hash");
    }

    @Test void invalidNewPasswordAndEncodingFailureCannotPartiallyMutateState() {
        assertThatThrownBy(() -> service.change(principal, "old", "short")).isInstanceOf(AppException.class);
        eligible();
        when(encoder.matches("old", "old-hash")).thenReturn(true);
        when(encoder.encode(NEW)).thenThrow(new IllegalStateException("safe-test"));
        assertThatThrownBy(() -> service.change(principal, "old", NEW)).isInstanceOf(IllegalStateException.class);
        assertThat(account.getPasswordHash()).isEqualTo("old-hash");
        assertThat(family.getRevokedAt()).isNull();
    }
}

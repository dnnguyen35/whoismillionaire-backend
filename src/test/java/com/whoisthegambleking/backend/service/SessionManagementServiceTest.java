package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AuthSessionMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class SessionManagementServiceTest {
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Player player = new Player("Guest", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, now.minusSeconds(60), now.plusSeconds(600));
    @Mock private CurrentIdentityService identities;
    @Mock private AuthSessionRepository families;
    @Mock private RefreshTokenRepository tokens;
    private SessionManagementService service;
    private PlayerPrincipal principal;

    @BeforeEach void setup() {
        service = new SessionManagementService(identities, families, tokens, Mappers.getMapper(AuthSessionMapper.class), Clock.fixed(now, ZoneOffset.UTC));
        principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), AccountRole.PLAYER);
    }

    @Test void currentLogoutIsIdempotentAndPreservesOriginalRevocationTime() {
        when(tokens.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        service.logout(principal);
        assertThat(family.getRevokedAt()).isEqualTo(now);
        service.logout(principal);
        assertThat(family.getRevokedAt()).isEqualTo(now);
    }

    @Test void logoutAllRevokesEveryOwnedFamilyIncludingExpiredOnes() {
        var expired = new AuthSession(player, PrincipalType.GUEST, now.minusSeconds(100), now.minusSeconds(1));
        when(tokens.findFamilyIds(player.getId())).thenReturn(List.of(expired.getId(), family.getId()));
        when(tokens.lockCurrentFamily(expired.getId(), player.getId())).thenReturn(Optional.of(expired));
        when(tokens.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        service.logoutAll(principal);
        assertThat(expired.getRevokedAt()).isEqualTo(now);
        assertThat(family.getRevokedAt()).isEqualTo(now);
    }

    @Test void foreignTargetIsNotLockedOrRevoked() {
        when(tokens.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        assertThatThrownBy(() -> service.revoke(principal, UUID.randomUUID())).isInstanceOf(AppException.class);
        assertThat(family.getRevokedAt()).isNull();
    }

    @Test void inactiveCurrentFamilyCannotRevokeOthers() {
        family.revoke(now.minusSeconds(1));
        when(tokens.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        when(tokens.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        assertThatThrownBy(() -> service.revoke(principal, family.getId())).isInstanceOf(AppException.class);
        assertThat(family.getRevokedAt()).isEqualTo(now.minusSeconds(1));
    }

    @Test void paginationIsBoundedBeforeRepositoryAccess() {
        assertThatThrownBy(() -> service.list(principal, 0, 101)).isInstanceOf(AppException.class);
        verifyNoInteractions(identities, tokens, families);
    }
}

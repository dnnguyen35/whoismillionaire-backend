package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RegistrationAuthenticationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T17:00:00Z");
    private static final String EMAIL = " New@EXAMPLE.TEST ";
    private static final String PASSWORD = " Exact public password fixture ";
    @Mock private AccountRegistrationService registration;
    @Mock private PlayerRepository players;
    @Mock private AuthSessionRepository families;
    @Mock private RefreshTokenIssuanceService refresh;
    @Mock private AccessTokenService accessTokens;
    private final Player player = new Player("New player", AvatarCode.AVATAR_01, NOW);
    private final PlayerProfileResponse profile = new PlayerProfileResponse(player.getId(), "New player", AvatarCode.AVATAR_01, NOW, NOW);

    @Test
    void persistsLinkBeforeInitialLocksAndReturnsOneClockBoundAccountFamilyAndCredentials() {
        registeredPlayer();
        var access = new AccessTokenService.AccessToken("access-fixture", NOW.plusSeconds(900));
        var credential = new RefreshTokenIssuanceService.IssuedRefreshToken("refresh-fixture", NOW.plusSeconds(604800));
        when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(refresh.issueInitial(eq(player.getId()), any())).thenReturn(credential);
        when(accessTokens.issue(eq(player), any())).thenReturn(access);
        var result = service().register(EMAIL, PASSWORD, "New player", null);
        var order = inOrder(registration, players, families, refresh, accessTokens);
        order.verify(registration).register(EMAIL, PASSWORD, "New player", null);
        order.verify(players).flush();
        order.verify(players).getReferenceById(player.getId());
        var saved = ArgumentCaptor.forClass(AuthSession.class);
        order.verify(families).saveAndFlush(saved.capture());
        var family = saved.getValue();
        order.verify(refresh).issueInitial(player.getId(), family.getId());
        order.verify(accessTokens).issue(player, family);
        assertThat(family.getPrincipalType()).isEqualTo(PrincipalType.ACCOUNT);
        assertThat(family.getCreatedAt()).isEqualTo(NOW);
        assertThat(family.getId().version()).isEqualTo(7);
        assertThat(family.getExpiresAt()).isEqualTo(NOW.plusSeconds(604800));
        assertThat(result.player()).isSameAs(profile);
        assertThat(result.authSessionId()).isEqualTo(family.getId());
        assertThat(result.sessionExpiresAt()).isEqualTo(family.getExpiresAt());
        assertThat(result.accessToken()).isSameAs(access);
        assertThat(result.refresh()).isSameAs(credential);
        assertThat(result.toString()).contains("[REDACTED]").doesNotContain(PASSWORD, credential.credential());
    }

    @Test
    void rejectedRegistrationCannotCreateAuthenticationState() {
        var failure = new AppException(ErrorCode.REGISTRATION_CONFLICT);
        when(registration.register(EMAIL, PASSWORD, "New player", null)).thenThrow(failure);
        assertThatThrownBy(() -> service().register(EMAIL, PASSWORD, "New player", null)).isSameAs(failure);
        verifyNoInteractions(players, families, refresh, accessTokens);
    }

    @Test
    void initialCredentialFailureCannotReturnPartialAuthenticationOrSignAccess() {
        registeredPlayer();
        when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var failure = new AppException(ErrorCode.INTERNAL_ERROR);
        when(refresh.issueInitial(eq(player.getId()), any())).thenThrow(failure);
        assertThatThrownBy(() -> service().register(EMAIL, PASSWORD, "New player", null)).isSameAs(failure);
        verifyNoInteractions(accessTokens);
    }

    private void registeredPlayer() {
        when(registration.register(EMAIL, PASSWORD, "New player", null)).thenReturn(profile);
        when(players.getReferenceById(player.getId())).thenReturn(player);
    }

    private RegistrationAuthenticationService service() {
        return new RegistrationAuthenticationService(registration, players, families, refresh, accessTokens,
                new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), Clock.fixed(NOW, ZoneOffset.UTC));
    }
}

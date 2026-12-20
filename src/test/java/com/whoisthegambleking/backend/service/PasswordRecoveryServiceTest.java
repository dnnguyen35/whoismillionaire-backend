package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PasswordRecoveryProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.PasswordMailOutbox;
import com.whoisthegambleking.backend.entity.PasswordResetToken;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PasswordRecoveryMapper;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PasswordRecoveryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class PasswordRecoveryServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private PasswordRecoveryRepository repository;
    @Mock private SessionManagementService sessions;
    @Mock private RefreshCredentialService credentials;
    @Mock private PasswordEncoder encoder;
    @Mock private ResetMailCipher cipher;
    private final Instant now = Instant.parse("2026-12-07T04:00:00Z");
    private final Account account = new Account("member@example.test", "old-hash", AccountRole.PLAYER, now.minusSeconds(120));
    private final Player player = new Player("Member", AvatarCode.AVATAR_01, now.minusSeconds(120));
    private PasswordRecoveryService service;
    private static final String NEW = " New password fixture 123 ";

    @BeforeEach void setup() {
        player.linkAccount(account, now.minusSeconds(120));
        service = new PasswordRecoveryService(identities, repository, sessions, new CredentialValidator(), credentials,
                encoder, cipher, new PasswordRecoveryProperties(null, false, null, null, null),
                Mappers.getMapper(PasswordRecoveryMapper.class), Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test void unknownIdentityProducesNoCredentialOrOutbox() {
        when(identities.findPlayerIdByEmail("missing@example.test")).thenReturn(Optional.empty());
        service.request(" MISSING@EXAMPLE.TEST ");
        verifyNoInteractions(repository, credentials, cipher, sessions, encoder);
    }

    @Test void knownIdentityPersistsOnlyHashAndEncryptedOutboxAndInvalidatesOldLinks() {
        when(identities.findPlayerIdByEmail(account.getEmail())).thenReturn(Optional.of(player.getId()));
        identity();
        var old = new PasswordResetToken(account, "b".repeat(64), now.minusSeconds(60), now.plusSeconds(60));
        when(repository.findUnusedIds(account.getId())).thenReturn(List.of(old.getId()));
        when(repository.lockToken(old.getId())).thenReturn(Optional.of(old));
        when(credentials.generate()).thenReturn("opaque-credential-fixture");
        when(credentials.hash("opaque-credential-fixture")).thenReturn("a".repeat(64));
        when(cipher.protect(eq("opaque-credential-fixture"), any())).thenReturn("encrypted-fixture");
        service.request(account.getEmail());
        var token = ArgumentCaptor.forClass(PasswordResetToken.class);
        var mail = ArgumentCaptor.forClass(PasswordMailOutbox.class);
        verify(repository).save(token.capture(), mail.capture());
        assertThat(token.getValue().getCredentialHash()).isEqualTo("a".repeat(64));
        assertThat(token.getValue().getExpiresAt()).isEqualTo(now.plusSeconds(900));
        assertThat(mail.getValue().getEncryptedCredential()).isEqualTo("encrypted-fixture");
        assertThat(old.getConsumedAt()).isEqualTo(now);
    }

    @Test void malformedCredentialIsDeniedBeforeRepositoryDiscovery() {
        when(credentials.hash("bad")).thenThrow(new AppException(ErrorCode.INVALID_REFRESH_TOKEN));
        assertThatThrownBy(() -> service.reset("bad", NEW)).isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException)e).getErrorCode()).isEqualTo(ErrorCode.INVALID_RESET_TOKEN));
        verifyNoInteractions(repository, identities, encoder, sessions);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void resetSucceedsOnlyBeforeExpiryAndConsumesTokenAndRevokesFamilies(boolean atExpiry) {
        var token = eligible(atExpiry);
        if (atExpiry) {
            assertThatThrownBy(() -> service.reset("raw", NEW)).isInstanceOf(AppException.class);
            assertThat(account.getPasswordHash()).isEqualTo("old-hash");
            assertThat(token.getConsumedAt()).isNull();
        } else {
            var family = new AuthSession(player, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));
            when(sessions.lockAll(player.getId())).thenReturn(List.of(family));
            when(encoder.encode(NEW)).thenReturn("new-hash");
            service.reset("raw", NEW);
            assertThat(account.getPasswordHash()).isEqualTo("new-hash");
            assertThat(account.getPasswordChangedAt()).isEqualTo(now);
            assertThat(token.getConsumedAt()).isEqualTo(now);
            assertThat(family.getRevokedAt()).isEqualTo(now);
        }
    }

    @Test void encodingFailureCannotConsumeCredentialOrChangePassword() {
        var token = eligible(false);
        when(encoder.encode(NEW)).thenThrow(new IllegalStateException("fixture"));
        assertThatThrownBy(() -> service.reset("raw", NEW)).isInstanceOf(IllegalStateException.class);
        assertThat(token.getConsumedAt()).isNull();
        assertThat(account.getPasswordHash()).isEqualTo("old-hash");
    }

    private PasswordResetToken eligible(boolean atExpiry) {
        identity();
        var token = new PasswordResetToken(account, "a".repeat(64), now.minusSeconds(60), atExpiry ? now : now.plusSeconds(900));
        when(credentials.hash("raw")).thenReturn("a".repeat(64));
        when(repository.findIdentity("a".repeat(64))).thenReturn(Optional.of(new PasswordRecoveryRepository.Identity(token.getId(), account.getId(), player.getId())));
        when(repository.findUnusedIds(account.getId())).thenReturn(List.of(token.getId()));
        when(repository.lockToken(token.getId())).thenReturn(Optional.of(token));
        return token;
    }

    private void identity() {
        when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        when(identities.lockCurrentAccount(account.getId())).thenReturn(Optional.of(account));
    }
}

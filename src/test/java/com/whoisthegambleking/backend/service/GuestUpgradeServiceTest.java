package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GuestUpgradeServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T08:00:00.123456Z");
    private static final Instant CREATED = NOW.minusSeconds(3600);
    private static final String EMAIL = "upgrade@example.test";
    private static final String PASSWORD = " Exact mật khẩu nâng cấp ";
    private static final String HASH = "{argon2id}$unit-test-hash";
    @Mock private PlayerRepository players;
    @Mock private AccountRepository accounts;
    @Mock private PasswordEncoder encoder;
    private final PlayerMapper mapper = Mappers.getMapper(PlayerMapper.class);
    private Player guest;
    private UpgradeFlow service;
    private AuthSession guestFamily;
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository tokens;
    @Mock private AuthSessionRepository families;
    @Mock private StringRedisTemplate redis;
    @Mock private RedisScript<List> script;
    @Mock private ResetMailCipher cipher;

    private final class UpgradeFlow {
        private final PendingSignupService pending;
        private final SignupCompletionService completion;

        private UpgradeFlow(PendingSignupService pending, SignupCompletionService completion) {
            this.pending = pending;
            this.completion = completion;
        }

        PlayerProfileResponse upgrade(UUID id, String email, String password) {
            var principal = id == null ? null : new PlayerPrincipal(id, PrincipalType.GUEST, null, guestFamily.getId(), AccountRole.PLAYER);
            var profile = completion.guestProfile(principal);
            var session = pending.begin(email, password, profile.nickname(), profile.avatarCode(), principal);
            var claim = new PendingSignupService.Claim(session.cookie(), session.pending(), session.cookie());
            return completion.complete(claim, principal, new SignupCompletionService.Outcome()).player();
        }
    }

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.initSynchronization();
        guest = new Player("Người chơi", AvatarCode.AVATAR_12, CREATED);
        guestFamily = new AuthSession(guest, PrincipalType.GUEST, CREATED.minusSeconds(60), NOW.plusSeconds(3600));
        lenient().when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(cipher.protect(anyString(), any())).thenReturn("encrypted-otp-fixture");
        lenient().when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenAnswer(call -> List.of("OK", call.getArgument(5), ""));
        service = serviceWith(mapper, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void clearSynchronization() { TransactionSynchronizationManager.clearSynchronization(); }

    private UpgradeFlow serviceWith(PlayerMapper selectedMapper, Clock selectedClock) {
        var random = new SecureRandom();
        var secrets = new RefreshCredentialService(random);
        var pending = new PendingSignupService(redis, script,
                new RateLimitProperties("test:upgrade", null, null, null, null, null, null, null),
                new CredentialValidator(), new PlayerProfileValidator(), encoder, secrets, cipher,
                JsonMapper.builder().build(), random, selectedClock, new SecretKeySpec(new byte[32], "HmacSHA256"));
        var completion = new SignupCompletionService(accounts, players, identities, tokens, families,
                mock(RefreshTokenIssuanceService.class), mock(AccessTokenService.class), selectedMapper, secrets,
                new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), selectedClock);
        return new UpgradeFlow(pending, completion);
    }

    private void findGuest() {
        guestFamily = new AuthSession(guest, PrincipalType.GUEST, CREATED.minusSeconds(60), NOW.plusSeconds(3600));
        when(identities.lockCurrentPlayer(guest.getId())).thenReturn(Optional.of(guest));
        lenient().when(tokens.findGuestFamilyIds(guest.getId())).thenReturn(List.of(guestFamily.getId()));
        lenient().when(tokens.lockCurrentFamily(guestFamily.getId(), guest.getId())).thenReturn(Optional.of(guestFamily));
    }

    private void allowUpgrade() {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.saveAndFlush(any(Account.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void upgradesLockedGuestWithStableIdentityProfileAndOneClockInstant() {
        allowUpgrade();
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        UUID originalId = guest.getId();
        // Existing profile edits must survive an upgrade as well as initial profile values.
        guest.updateProfile("Tiến cờ", AvatarCode.AVATAR_07, NOW.minusSeconds(10));
        var result = serviceWith(mapper, clock).upgrade(originalId, "  UPGRADE@EXAMPLE.TEST  ", PASSWORD);

        var saved = ArgumentCaptor.forClass(Account.class);
        var order = inOrder(identities, players, accounts, encoder);
        order.verify(identities).lockCurrentPlayer(originalId);
        order.verify(encoder).encode(PASSWORD);
        order.verify(accounts).findBySignupId(any());
        order.verify(identities).lockCurrentPlayer(originalId);
        order.verify(accounts).findByEmail(EMAIL);
        order.verify(accounts).saveAndFlush(saved.capture());
        order.verify(players).flush();
        verify(clock, atLeastOnce()).instant();
        verifyNoMoreInteractions(players, accounts, encoder, clock);
        var account = saved.getValue();
        assertThat(guest.getAccount()).isSameAs(account);
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getPasswordHash()).isEqualTo(HASH).isNotEqualTo(PASSWORD);
        assertThat(account.getRole()).isEqualTo(AccountRole.PLAYER);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getCreatedAt()).isEqualTo(NOW);
        assertThat(account.getUpdatedAt()).isEqualTo(NOW);
        assertThat(account.getPasswordChangedAt()).isEqualTo(NOW);
        assertThat(account.getRevision()).isZero();
        assertThat(account.getId().version()).isEqualTo(7);
        assertThat(account.getId().variant()).isEqualTo(2);
        assertThat(account.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(result.playerId()).isEqualTo(originalId);
        assertThat(result.createdAt()).isEqualTo(CREATED);
        assertThat(result.updatedAt()).isEqualTo(NOW);
        assertThat(result.nickname()).isEqualTo("Tiến cờ");
        assertThat(result.avatarCode()).isEqualTo(AvatarCode.AVATAR_07);
        assertThat(guest.getRevision()).isZero(); // JPA owns increments, not the service.
        assertThat(result).isEqualTo(mapper.toResponse(guest));
        var json = JsonMapper.builder().build();
        String serialized = json.writeValueAsString(result);
        assertThat(json.readValue(serialized, Map.class).keySet()).containsExactlyInAnyOrder(
                "playerId", "nickname", "avatarCode", "createdAt", "updatedAt");
        assertThat(serialized).doesNotContain(EMAIL, PASSWORD, HASH, account.getId().toString());
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void preservesAllExistingAvatarChoices(AvatarCode avatar) {
        guest = new Player("Người chơi", avatar, CREATED);
        allowUpgrade();
        assertThat(service.upgrade(guest.getId(), EMAIL, PASSWORD).avatarCode()).isEqualTo(avatar);
    }

    @Test
    void missingTrustedIdentityFailsBeforeValidationOrAnyCollaborator() {
        assertError(() -> service.upgrade(null, null, null), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(players, accounts, encoder);
    }

    static Stream<Arguments> invalidCredentials() {
        return Stream.of(Arguments.of(null, PASSWORD), Arguments.of("", PASSWORD),
                Arguments.of("invalid", PASSWORD), Arguments.of("x".repeat(513), PASSWORD),
                Arguments.of(EMAIL, null), Arguments.of(EMAIL, "short"),
                Arguments.of(EMAIL, "a".repeat(129)), Arguments.of(EMAIL, "a".repeat(15) + "\n"),
                Arguments.of(EMAIL, "a".repeat(15) + "\uD800"));
    }

    @ParameterizedTest
    @MethodSource("invalidCredentials")
    void invalidCredentialsDoNotHashWriteOrMutateAuthorizedGuest(String email, String password) {
        findGuest();
        assertError(() -> service.upgrade(guest.getId(), email, password), ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(players, accounts, encoder);
        assertUnchangedGuest();
    }

    @Test
    void missingPlayerDoesNotCreateOrClaimAnotherPlayer() {
        UUID missing = UUID.fromString("00000000-0000-0000-0000-000000000001");
        assertError(() -> service.upgrade(missing, EMAIL, PASSWORD), ErrorCode.UNAUTHENTICATED);
        verify(identities).lockCurrentPlayer(missing);
        verifyNoMoreInteractions(players);
        verifyNoInteractions(accounts, encoder);
        assertUnchangedGuest();
    }

    @ParameterizedTest
    @EnumSource(AccountRole.class)
    void alreadyLinkedPlayerCannotBeRelinkedOrReassigned(AccountRole role) {
        var existing = new Account("old@example.test", "old-hash", role, CREATED);
        guest.linkAccount(existing, CREATED);
        findGuest();
        assertError(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD), ErrorCode.FORBIDDEN);
        assertThat(guest.getAccount()).isSameAs(existing);
        assertThat(guest.getUpdatedAt()).isEqualTo(CREATED);
        assertThat(existing.getPasswordHash()).isEqualTo("old-hash");
        verifyNoInteractions(accounts, encoder);
    }

    @Test
    void repeatedUpgradeDoesNotCreateAnotherAccount() {
        allowUpgrade();
        var first = service.upgrade(guest.getId(), EMAIL, PASSWORD);
        var linked = guest.getAccount();
        assertError(() -> service.upgrade(guest.getId(), "other@example.test", PASSWORD),
                ErrorCode.FORBIDDEN);
        assertThat(guest.getAccount()).isSameAs(linked);
        assertThat(mapper.toResponse(guest)).isEqualTo(first);
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verify(accounts).saveAndFlush(any(Account.class));
        verifyNoMoreInteractions(accounts);
        verify(encoder).encode(PASSWORD);
        verifyNoMoreInteractions(encoder);
    }

    @Test
    void existingNormalizedEmailDoesNotChangeGuestOrStoredHash() {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var existing = new Account(EMAIL, "existing-hash", AccountRole.ADMIN, CREATED);
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(existing));
        assertError(() -> service.upgrade(guest.getId(), " UPGRADE@EXAMPLE.TEST ", PASSWORD),
                ErrorCode.REGISTRATION_CONFLICT);
        assertUnchangedGuest();
        assertThat(existing.getPasswordHash()).isEqualTo("existing-hash");
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verifyNoMoreInteractions(accounts);
        verify(encoder).encode(PASSWORD);
    }

    @Test
    void backwardClockRejectsLinkWithinTheCompletionTransaction() {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var earlier = serviceWith(mapper, Clock.fixed(CREATED.minusNanos(1), ZoneOffset.UTC));
        assertThatThrownBy(() -> earlier.upgrade(guest.getId(), EMAIL, PASSWORD))
                .isInstanceOf(IllegalArgumentException.class);
        assertUnchangedGuest();
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verify(accounts).saveAndFlush(any());
        verifyNoMoreInteractions(accounts);
    }

    @Test
    void equalClockInstantIsAllowedWithoutChangingOriginalCreationTime() {
        allowUpgrade();
        var result = serviceWith(mapper, Clock.fixed(CREATED, ZoneOffset.UTC))
                .upgrade(guest.getId(), EMAIL, PASSWORD);
        assertThat(result.createdAt()).isEqualTo(CREATED);
        assertThat(result.updatedAt()).isEqualTo(CREATED);
        assertThat(guest.getAccount().getCreatedAt()).isEqualTo(CREATED);
    }

    @Test
    void checksLastProfileUpdateRatherThanOnlyPlayerCreationTime() {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        guest.updateProfile("Đã cập nhật", AvatarCode.AVATAR_02, NOW.plusNanos(1));
        var before = mapper.toResponse(guest);
        assertThatThrownBy(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(mapper.toResponse(guest)).isEqualTo(before);
        assertThat(guest.getAccount()).isNull();
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verify(accounts).saveAndFlush(any());
        verifyNoMoreInteractions(accounts);
    }

    @Test
    void lockFailurePropagatesWithoutOtherWork() {
        var failure = new PessimisticLockingFailureException("test lock timeout");
        when(identities.lockCurrentPlayer(guest.getId())).thenThrow(failure);
        assertThatThrownBy(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD)).isSameAs(failure);
        verifyNoInteractions(accounts, encoder);
        assertUnchangedGuest();
    }

    @Test
    void emailLookupFailureAfterPendingHashingPropagatesWithoutMutation() {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var failure = new IllegalStateException("lookup unavailable");
        when(accounts.findByEmail(EMAIL)).thenThrow(failure);
        assertThatThrownBy(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD)).isSameAs(failure);
        verify(encoder).encode(PASSWORD);
        assertUnchangedGuest();
    }

    @Test
    void encodingFailureLeavesGuestUnchangedAndDoesNotWriteAccount() {
        findGuest();
        var failure = new IllegalStateException("encoder unavailable");
        when(encoder.encode(PASSWORD)).thenThrow(failure);
        assertThatThrownBy(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD)).isSameAs(failure);
        assertUnchangedGuest();
        verifyNoInteractions(accounts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"uq_accounts_email", "PUBLIC.UQ_ACCOUNTS_EMAIL_INDEX_7"})
    void uniqueEmailRaceUsesSafeErrorAndDoesNotLink(String constraintName) {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.saveAndFlush(any(Account.class))).thenThrow(violation(constraintName, "23505"));
        assertError(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD), ErrorCode.REGISTRATION_CONFLICT);
        assertUnchangedGuest();
    }

    static Stream<Arguments> unrelatedConstraints() {
        return Stream.of(Arguments.of("accounts_pkey", "23505"), Arguments.of(null, "23505"),
                Arguments.of("uq_players_account", "23505"), Arguments.of("uq_accounts_email", "23503"),
                Arguments.of("uq_accounts_email_other", "23505"));
    }

    @ParameterizedTest
    @MethodSource("unrelatedConstraints")
    void otherAccountConstraintFailuresPropagateWithoutLinking(String name, String state) {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var failure = violation(name, state);
        when(accounts.saveAndFlush(any(Account.class))).thenThrow(failure);
        assertThatThrownBy(() -> service.upgrade(guest.getId(), EMAIL, PASSWORD)).isSameAs(failure);
        assertUnchangedGuest();
    }

    @Test
    void linksTheManagedAccountReturnedByRepository() {
        findGuest();
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var managed = new Account(EMAIL, HASH, AccountRole.PLAYER, NOW);
        when(accounts.saveAndFlush(any(Account.class))).thenReturn(managed);
        service.upgrade(guest.getId(), EMAIL, PASSWORD);
        assertThat(guest.getAccount()).isSameAs(managed);
    }

    @Test
    void mapperFailurePropagatesToTheTransactionBoundary() {
        allowUpgrade();
        var failingMapper = mock(PlayerMapper.class);
        var failure = new IllegalStateException("mapper failed");
        when(failingMapper.toResponse(guest)).thenReturn(mapper.toResponse(guest)).thenThrow(failure);
        assertThatThrownBy(() -> serviceWith(failingMapper, Clock.fixed(NOW, ZoneOffset.UTC))
                .upgrade(guest.getId(), EMAIL, PASSWORD)).isSameAs(failure);
        // This unit fixture is not a database: in-memory mutation is not rolled back.
        assertThat(guest.getAccount()).isNotNull();
    }

    private DataIntegrityViolationException violation(String name, String state) {
        var jdbc = new SQLException("private test details", state);
        return new DataIntegrityViolationException("private write failure",
                new ConstraintViolationException("private constraint failure", jdbc, name));
    }

    private void assertUnchangedGuest() {
        assertThat(guest.getAccount()).isNull();
        assertThat(guest.getCreatedAt()).isEqualTo(CREATED);
        assertThat(guest.getUpdatedAt()).isEqualTo(CREATED);
        assertThat(guest.getNickname()).isEqualTo("Người chơi");
        assertThat(guest.getAvatarCode()).isEqualTo(AvatarCode.AVATAR_12);
        assertThat(guest.getRevision()).isZero();
    }

    private void assertError(Runnable operation, ErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOf(AppException.class).satisfies(error -> {
            var app = (AppException) error;
            assertThat(app.getErrorCode()).isEqualTo(code);
            assertThat(app.getStatus()).isEqualTo(code.getStatus());
            assertThat(app.getMessage()).isEqualTo(code.getMessage());
            assertThat(app.getCause()).isNull();
            assertThat(app.toString()).doesNotContain(EMAIL, PASSWORD, HASH, "private");
        });
    }
}

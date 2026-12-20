package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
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
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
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
class AccountRegistrationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T07:00:00.123456Z");
    private static final String EMAIL = "player@example.test";
    private static final String PASSWORD = " Exact secret with spaces ";
    private static final String HASH = "{argon2id}$unit-test-encoded-hash";
    @Mock private AccountRepository accounts;
    @Mock private PlayerRepository players;
    @Mock private PasswordEncoder encoder;
    private final PlayerMapper mapper = Mappers.getMapper(PlayerMapper.class);
    private RegistrationFlow service;
    @Mock private AuthSessionRepository families;
    @Mock private StringRedisTemplate redis;
    @Mock private RedisScript<List> script;
    @Mock private ResetMailCipher cipher;

    private record RegistrationFlow(PendingSignupService pending, SignupCompletionService completion) {
        PlayerProfileResponse register(String email, String password, String nickname, AvatarCode avatar) {
            var session = pending.begin(email, password, nickname, avatar, null);
            // Synthetic already-verified claim: these cases cover validation/persistence,
            // while OTP proof/claim ownership are exercised in the dedicated signup tests.
            var claim = new PendingSignupService.Claim(session.cookie(), session.pending(), session.cookie());
            return completion.complete(claim, null, new SignupCompletionService.Outcome()).player();
        }
    }

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.initSynchronization();
        lenient().when(families.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(cipher.protect(anyString(), any())).thenReturn("encrypted-otp-fixture");
        lenient().when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenAnswer(call -> List.of("OK", call.getArgument(5), ""));
        service = serviceWith(mapper, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void clearSynchronization() { TransactionSynchronizationManager.clearSynchronization(); }

    private RegistrationFlow serviceWith(PlayerMapper selectedMapper, Clock selectedClock) {
        var random = new SecureRandom();
        var secrets = new RefreshCredentialService(random);
        var pending = new PendingSignupService(redis, script,
                new RateLimitProperties("test:registration", null, null, null, null, null, null, null),
                new CredentialValidator(), new PlayerProfileValidator(), encoder, secrets, cipher,
                JsonMapper.builder().build(), random, selectedClock, new SecretKeySpec(new byte[32], "HmacSHA256"));
        var completion = new SignupCompletionService(accounts, players, mock(LoginIdentityRepository.class),
                mock(RefreshTokenRepository.class), families, mock(RefreshTokenIssuanceService.class),
                mock(AccessTokenService.class), selectedMapper, secrets,
                new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7)), selectedClock);
        return new RegistrationFlow(pending, completion);
    }

    private void allowSaves() {
        when(accounts.saveAndFlush(any(Account.class))).thenAnswer(call -> call.getArgument(0));
        when(players.saveAndFlush(any(Player.class))).thenAnswer(call -> call.getArgument(0));
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
    }

    @Test
    void createsActivePlayerAccountAndLinkedProfileWithOneClockInstantAndSafeResponse() {
        allowSaves();
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        var result = serviceWith(mapper, clock).register("  PLAYER@Example.Test  ", PASSWORD,
                "  Tiến\u00a0   cờ  ", null);

        var accountArgument = ArgumentCaptor.forClass(Account.class);
        var playerArgument = ArgumentCaptor.forClass(Player.class);
        var order = inOrder(accounts, encoder, players);
        order.verify(encoder).encode(PASSWORD);
        order.verify(accounts).findBySignupId(any());
        order.verify(accounts).findByEmail(EMAIL);
        order.verify(accounts).saveAndFlush(accountArgument.capture());
        order.verify(players).saveAndFlush(playerArgument.capture());
        verify(clock, atLeastOnce()).instant();
        verifyNoMoreInteractions(accounts, players, encoder, clock);
        var account = accountArgument.getValue();
        var player = playerArgument.getValue();
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getPasswordHash()).isEqualTo(HASH).isNotEqualTo(PASSWORD);
        assertThat(account.getRole()).isEqualTo(AccountRole.PLAYER);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getCreatedAt()).isEqualTo(NOW);
        assertThat(account.getUpdatedAt()).isEqualTo(NOW);
        assertThat(account.getPasswordChangedAt()).isEqualTo(NOW);
        assertThat(account.getRevision()).isZero();
        assertThat(player.getAccount()).isSameAs(account);
        assertThat(player.getNickname()).isEqualTo("Tiến cờ");
        assertThat(player.getAvatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        assertThat(player.getCreatedAt()).isEqualTo(NOW);
        assertThat(player.getUpdatedAt()).isEqualTo(NOW);
        assertThat(player.getRevision()).isZero();
        for (var id : new java.util.UUID[]{account.getId(), player.getId()}) {
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.variant()).isEqualTo(2);
            assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        }
        assertThat(account.getId()).isNotEqualTo(player.getId());
        assertThat(result).isEqualTo(mapper.toResponse(player));
        var json = JsonMapper.builder().build();
        String serialized = json.writeValueAsString(result);
        assertThat(json.readValue(serialized, Map.class).keySet()).containsExactlyInAnyOrder(
                "playerId", "nickname", "avatarCode", "createdAt", "updatedAt");
        assertThat(serialized).doesNotContain(EMAIL, PASSWORD, HASH, account.getId().toString());
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void preservesEveryApprovedExplicitAvatar(AvatarCode avatar) {
        allowSaves();
        assertThat(service.register(EMAIL, PASSWORD, "Player", avatar).avatarCode()).isEqualTo(avatar);
    }

    @Test
    void normalizesNicknameAndAcceptsEmailAndProfileStorageBoundaries() {
        allowSaves();
        String email = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
        String rawNickname = Normalizer.normalize("ế".repeat(40), Normalizer.Form.NFD);
        var result = service.register(email, PASSWORD, rawNickname, null);
        var account = ArgumentCaptor.forClass(Account.class);
        verify(accounts).saveAndFlush(account.capture());
        assertThat(account.getValue().getEmail()).hasSize(254).isEqualTo(email);
        assertThat(result.nickname()).isEqualTo("ế".repeat(40));
    }

    static Stream<Arguments> invalidInputs() {
        return Stream.of(
                Arguments.of(null, PASSWORD, "Player", "email"),
                Arguments.of("", PASSWORD, "Player", "email"),
                Arguments.of("not an email", PASSWORD, "Player", "email"),
                Arguments.of("x".repeat(513), PASSWORD, "Player", "email"),
                Arguments.of(EMAIL, null, "Player", "password"),
                Arguments.of(EMAIL, "too short", "Player", "password"),
                Arguments.of(EMAIL, "a".repeat(129), "Player", "password"),
                Arguments.of(EMAIL, "a".repeat(15) + "\n", "Player", "password"),
                Arguments.of(EMAIL, "a".repeat(15) + "\uD800", "Player", "password"),
                Arguments.of(EMAIL, PASSWORD, null, "nickname"),
                Arguments.of(EMAIL, PASSWORD, "A", "nickname"),
                Arguments.of(EMAIL, PASSWORD, "A\tB", "nickname"),
                Arguments.of(EMAIL, PASSWORD, "Đ".repeat(41), "nickname"));
    }

    @ParameterizedTest
    @MethodSource("invalidInputs")
    void rejectsValidationBeforeLookupsHashingOrWrites(String email, String password, String nickname, String field) {
        assertThatThrownBy(() -> service.register(email, password, nickname, null))
                .isInstanceOf(AppException.class).satisfies(error -> {
                    var app = (AppException) error;
                    assertThat(app.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
                    assertThat(app.getDetails()).singleElement().satisfies(detail ->
                            assertThat(detail.field()).isEqualTo(field));
                });
        verifyNoInteractions(accounts, players, encoder);
    }

    @ParameterizedTest
    @EnumSource(AccountRole.class)
    void rejectsExistingCanonicalIdentityWithoutChangingAccount(AccountRole role) {
        var existing = new Account(EMAIL, "existing-encoded-hash", role, NOW.minusSeconds(3600));
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(existing));
        assertRegistrationConflict(() -> service.register(" PLAYER@EXAMPLE.TEST ", PASSWORD, "Player", null));
        assertThat(existing.getPasswordHash()).isEqualTo("existing-encoded-hash");
        assertThat(existing.getRole()).isEqualTo(role);
        assertThat(existing.getUpdatedAt()).isEqualTo(NOW.minusSeconds(3600));
        assertThat(existing.getRevision()).isZero();
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verifyNoMoreInteractions(accounts);
        verify(encoder).encode(PASSWORD);
        verifyNoInteractions(players);
    }

    @Test
    void lookupFailureAfterPendingHashingPropagatesBeforeDatabaseWrites() {
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var failure = new IllegalStateException("repository unavailable");
        when(accounts.findByEmail(EMAIL)).thenThrow(failure);
        assertThatThrownBy(() -> service.register(EMAIL, PASSWORD, "Player", null)).isSameAs(failure);
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verifyNoMoreInteractions(accounts);
        verify(encoder).encode(PASSWORD);
        verifyNoInteractions(players);
    }

    @Test
    void encoderFailurePropagatesWithoutSavingEitherEntity() {
        var failure = new IllegalStateException("encoder unavailable");
        when(encoder.encode(PASSWORD)).thenThrow(failure);
        assertThatThrownBy(() -> service.register(EMAIL, PASSWORD, "Player", null)).isSameAs(failure);
        verifyNoInteractions(accounts, players);
    }

    @ParameterizedTest
    @ValueSource(strings = {"uq_accounts_email", "UQ_ACCOUNTS_EMAIL", "PUBLIC.UQ_ACCOUNTS_EMAIL_INDEX_7",
            "public.uq_accounts_email_index_AB12",
            "PUBLIC.UQ_ACCOUNTS_EMAIL INDEX PUBLIC.UQ_ACCOUNTS_EMAIL_INDEX_A"})
    void translatesOnlyNamedUniqueEmailRaceAndDoesNotSavePlayer(String name) {
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var violation = violation(name, "23505");
        when(accounts.saveAndFlush(any(Account.class))).thenThrow(violation);
        assertRegistrationConflict(() -> service.register(EMAIL, PASSWORD, "Player", null));
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verify(accounts).saveAndFlush(any(Account.class));
        verifyNoMoreInteractions(accounts);
        verifyNoInteractions(players);
    }

    static Stream<Arguments> otherConstraints() {
        return Stream.of(Arguments.of(null, "23505"), Arguments.of("accounts_pkey", "23505"),
                Arguments.of("uq_players_account", "23505"), Arguments.of("ck_accounts_email", "23513"),
                Arguments.of("uq_accounts_email", "23503"), Arguments.of("uq_accounts_email", null),
                Arguments.of("uq_accounts_email_other", "23505"),
                Arguments.of("PUBLIC.UQ_ACCOUNTS_EMAIL_INDEX_NOTHEX", "23505"),
                Arguments.of("PUBLIC.UQ_ACCOUNTS_EMAIL INDEX PUBLIC.OTHER_INDEX_A", "23505"),
                Arguments.of("uq_accounts_email ON accounts(email)", "23505"));
    }

    @ParameterizedTest
    @MethodSource("otherConstraints")
    void unrelatedIntegrityFailureIsNotMisreportedAsDuplicateEmail(String name, String sqlState) {
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var failure = violation(name, sqlState);
        when(accounts.saveAndFlush(any(Account.class))).thenThrow(failure);
        assertThatThrownBy(() -> service.register(EMAIL, PASSWORD, "Player", null)).isSameAs(failure);
        verifyNoInteractions(players);
    }

    @Test
    void errorTextContainingConstraintNameIsNotTrustedAsMetadata() {
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        var failure = new DataIntegrityViolationException("uq_accounts_email 23505 private SQL");
        when(accounts.saveAndFlush(any(Account.class))).thenThrow(failure);
        assertThatThrownBy(() -> service.register(EMAIL, PASSWORD, "Player", null)).isSameAs(failure);
        verifyNoInteractions(players);
    }

    @Test
    void linksTheManagedAccountReturnedByRepository() {
        var managed = new Account(EMAIL, HASH, AccountRole.PLAYER, NOW);
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.saveAndFlush(any(Account.class))).thenReturn(managed);
        when(players.saveAndFlush(any(Player.class))).thenAnswer(call -> call.getArgument(0));
        service.register(EMAIL, PASSWORD, "Player", null);
        var player = ArgumentCaptor.forClass(Player.class);
        verify(players).saveAndFlush(player.capture());
        assertThat(player.getValue().getAccount()).isSameAs(managed);
    }

    @Test
    void playerSaveFailurePropagatesInsteadOfReturningSuccessOrRetrying() {
        when(encoder.encode(PASSWORD)).thenReturn(HASH);
        when(accounts.saveAndFlush(any(Account.class))).thenAnswer(call -> call.getArgument(0));
        var failure = new DataIntegrityViolationException("player insert rejected");
        when(players.saveAndFlush(any(Player.class))).thenThrow(failure);
        assertThatThrownBy(() -> service.register(EMAIL, PASSWORD, "Player", null)).isSameAs(failure);
        verify(accounts).findBySignupId(any());
        verify(accounts).findByEmail(EMAIL);
        verify(accounts).saveAndFlush(any(Account.class));
        verify(players).saveAndFlush(any(Player.class));
        verifyNoMoreInteractions(accounts, players);
    }

    @Test
    void mappingFailurePropagatesSoTransactionCanRollBack() {
        allowSaves();
        var failingMapper = mock(PlayerMapper.class);
        var failure = new IllegalStateException("mapping rejected");
        when(failingMapper.toResponse(any(Player.class))).thenThrow(failure);
        assertThatThrownBy(() -> serviceWith(failingMapper, Clock.fixed(NOW, ZoneOffset.UTC))
                .register(EMAIL, PASSWORD, "Player", null)).isSameAs(failure);
    }

    private DataIntegrityViolationException violation(String name, String state) {
        var jdbc = new SQLException("private SQL/email/hash must not be echoed", state);
        var hibernate = new ConstraintViolationException("private metadata failure", jdbc, name);
        return new DataIntegrityViolationException("private write failure", hibernate);
    }

    private void assertRegistrationConflict(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOf(AppException.class).satisfies(error -> {
            var app = (AppException) error;
            assertThat(app.getErrorCode()).isEqualTo(ErrorCode.REGISTRATION_CONFLICT);
            assertThat(app.getStatus().value()).isEqualTo(409);
            assertThat(app.getMessage()).isEqualTo(ErrorCode.REGISTRATION_CONFLICT.getMessage());
            assertThat(app.getDetails()).isEmpty();
            assertThat(app.getCause()).isNull();
            assertThat(app.toString()).doesNotContain(EMAIL, PASSWORD, HASH, "private");
        });
    }
}

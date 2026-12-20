package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.GamblekingBackendApplication;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = {GamblekingBackendApplication.class, RefreshRotationPersistenceTest.FixtureConfiguration.class})
@ActiveProfiles("test")
@MockitoSpyBean(types = {AccessTokenService.class, RefreshTokenRepository.class})
class RefreshRotationPersistenceTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:refresh-rotation-" + UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-06T14:00:00.123456Z");
    private static final String EMAIL = "rotation@example.test";
    private static final String PASSWORD = " Exact mật khẩu refresh ";
    private static final List<String> TABLES = List.of("accounts", "players", "auth_sessions", "refresh_tokens",
            "categories", "subcategories", "questions", "question_versions", "admin_audit_logs");
    private final LoginService login;
    private final RefreshTokenIssuanceService issuance;
    private final RefreshTokenService refresh;
    private final RefreshCredentialService credentials;
    private final RefreshTokenRepository tokens;
    private final AccessTokenService accessTokens;
    private final PlayerRepository players;
    private final AccountRepository accounts;
    private final AuthSessionRepository families;
    private final PasswordEncoder encoder;
    private final JwtDecoder decoder;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final EntityManagerFactory entityManagerFactory;
    private final PlatformTransactionManager transactions;
    private UUID playerId;
    private UUID accountId;
    private UUID guestId;
    private UUID guestFamilyId;

    @Autowired
    RefreshRotationPersistenceTest(LoginService login, RefreshTokenIssuanceService issuance, RefreshTokenService refresh,
                                   RefreshCredentialService credentials, RefreshTokenRepository tokens,
                                   AccessTokenService accessTokens, PlayerRepository players, AccountRepository accounts,
                                   AuthSessionRepository families, PasswordEncoder encoder, JwtDecoder decoder, Clock clock,
                                   JdbcTemplate jdbc, EntityManager entityManager, EntityManagerFactory entityManagerFactory,
                                   PlatformTransactionManager transactions) {
        this.login = login;
        this.issuance = issuance;
        this.refresh = refresh;
        this.credentials = credentials;
        this.tokens = tokens;
        this.accessTokens = accessTokens;
        this.players = players;
        this.accounts = accounts;
        this.families = families;
        this.encoder = encoder;
        this.decoder = decoder;
        this.clock = clock;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.entityManagerFactory = entityManagerFactory;
        this.transactions = transactions;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean
        @Primary
        Clock refreshClock() {
            var clock = mock(Clock.class);
            when(clock.instant()).thenReturn(NOW);
            when(clock.getZone()).thenReturn(ZoneOffset.UTC);
            return clock;
        }

        @Bean
        @Primary
        SecureRandom deterministicRefreshRandom() {
            // Public test sequence, unique across threads; never a production generator.
            return new SecureRandom() {
                private final AtomicInteger sequence = new AtomicInteger();

                @Override
                public void nextBytes(byte[] bytes) {
                    int value = sequence.incrementAndGet();
                    for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (value + i);
                }
            };
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET LOCK_TIMEOUT 5000");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "6");
    }

    @BeforeEach
    void seedDisposableDatabase() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        when(clock.instant()).thenReturn(NOW);
        for (String table : List.of("refresh_tokens", "auth_sessions", "players", "accounts", "categories")) {
            jdbc.update("DELETE FROM " + table);
        }
        var account = accounts.saveAndFlush(new Account(EMAIL, encoder.encode(PASSWORD), AccountRole.PLAYER, NOW.minusSeconds(60)));
        var player = new Player("Refresh player", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
        player.linkAccount(account, NOW.minusSeconds(60));
        playerId = players.saveAndFlush(player).getId();
        accountId = account.getId();
        var guest = players.saveAndFlush(new Player("Guest", AvatarCode.AVATAR_02, NOW.minusSeconds(60)));
        guestId = guest.getId();
        guestFamilyId = families.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST,
                NOW.minusSeconds(60), NOW.plusSeconds(3600))).getId();
        jdbc.update("INSERT INTO categories(code) VALUES ('ROTATION_PRESERVE')");
    }

    @Test
    void joinedLoginAndInitialIssuanceCommitHashOnlyAndRotationKeepsAbsoluteExpiry() {
        var initial = issueAccount(); // Real Argon2 login + initial credential in one caller transaction.
        var before = snapshot();
        assertError(() -> issuance.issueInitial(playerId, initial.familyId()), ErrorCode.REFRESH_ALREADY_ISSUED);
        assertThat(snapshot()).isEqualTo(before);
        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        var result = refresh.rotate(initial.credential()).orElseThrow();
        var rows = tokenRows(initial.familyId());
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().get("CREDENTIAL_HASH")).isEqualTo(credentials.hash(initial.credential()));
        assertThat(instant(rows.getFirst().get("USED_AT"))).isEqualTo(NOW.plusSeconds(30));
        assertThat(rows.get(1).get("CREDENTIAL_HASH")).isEqualTo(credentials.hash(result.refreshCredential()));
        assertThat(rows.get(1).get("GENERATION")).isEqualTo(1L);
        assertThat(rows.get(1).get("USED_AT")).isNull();
        assertThat(rows.get(1).get("ID")).isInstanceOfSatisfying(UUID.class, id -> assertThat(id.version()).isEqualTo(7));
        assertThat(rows.toString()).doesNotContain(initial.credential(), result.refreshCredential());
        assertThat(result.refreshExpiresAt()).isEqualTo(initial.expiresAt());
        var jwt = decoder.decode(result.accessToken().value());
        var principal = (PlayerPrincipal) new PlayerPrincipalConverter(clock).convert(jwt).getPrincipal();
        assertThat(principal.playerId()).isEqualTo(playerId);
        assertThat(principal.accountId()).isEqualTo(accountId);
        assertThat(principal.authSessionId()).isEqualTo(initial.familyId());
        assertThat(principal.role()).isEqualTo(AccountRole.PLAYER);
        assertThat(jwt.getExpiresAt()).isEqualTo(result.accessToken().expiresAt());
        assertPreservedExcept(before, "refresh_tokens");
        // Reloaded family bounds the next JWT to its absolute deadline, not another 7 days.
        when(clock.instant()).thenReturn(initial.expiresAt().minusSeconds(2));
        var last = refresh.rotate(result.refreshCredential()).orElseThrow();
        assertThat(last.refreshExpiresAt()).isEqualTo(initial.expiresAt());
        assertThat(decoder.decode(last.accessToken().value()).getExpiresAt())
                .isEqualTo(initial.expiresAt().truncatedTo(ChronoUnit.SECONDS));
    }

    @Test
    void initialIssuanceJoinsCallerRollbackAfterLoginFamilyAndHashAreFlushed() {
        var before = snapshot();
        var failure = new IllegalStateException("fixture-caller-failure");
        assertThatThrownBy(() -> transaction().executeWithoutResult(status -> {
            var initial = issueAccount();
            assertThat(tokenRows(initial.familyId())).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isEqualTo(2);
            throw failure;
        })).isSameAs(failure);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void concurrentInitialIssuanceAllowsOneCredentialAndRejectsWaitingDuplicate() throws Exception {
        var before = snapshot();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            boolean exists = (boolean) invocation.callRealMethod();
            if (!exists) {
                entered.countDown();
                awaitLatch(release);
            }
            return exists;
        }).when(tokens).hasTokensForFamily(guestFamilyId);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> issuance.issueInitial(guestId, guestFamilyId));
            awaitLatch(entered);
            var second = executor.submit(() -> catchThrowableOfType(AppException.class,
                    () -> issuance.issueInitial(guestId, guestFamilyId)));
            awaitBlockedTransaction();
            assertThat(second.isDone()).isFalse();
            release.countDown();
            var winner = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS).getErrorCode()).isEqualTo(ErrorCode.REFRESH_ALREADY_ISSUED);
            var rows = tokenRows(guestFamilyId);
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().get("GENERATION")).isEqualTo(0L);
            assertThat(rows.getFirst().get("CREDENTIAL_HASH")).isEqualTo(credentials.hash(winner.credential()));
            assertPreservedExcept(before, "refresh_tokens");
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void signingFailureReturnsNoRotationAndPreservesAllCommittedRows() {
        var initial = issueAccount();
        var before = snapshot();
        doThrow(new AppException(ErrorCode.INTERNAL_ERROR)).when(accessTokens).issue(any(), any());
        assertError(() -> refresh.rotate(initial.credential()), ErrorCode.INTERNAL_ERROR);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void failureAfterSuccessorFlushRollsBackConsumptionAndInsertion() {
        var initial = issueAccount();
        var before = snapshot();
        var failure = new DataIntegrityViolationException("fixture-after-flush-failure");
        doAnswer(invocation -> {
            invocation.callRealMethod();
            var rows = tokenRows(initial.familyId());
            assertThat(rows).hasSize(2);
            assertThat(rows.getFirst().get("USED_AT")).isNotNull();
            throw failure;
        }).when(tokens).saveAndFlush(any());
        assertThatThrownBy(() -> refresh.rotate(initial.credential())).isSameAs(failure);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void commitFailureAfterServiceResultRestoresOldTokenAndRemovesSuccessor() {
        var initial = issueAccount();
        var before = snapshot();
        doAnswer(invocation -> {
            var saved = (RefreshToken) invocation.callRealMethod();
            assertThat(tokenRows(initial.familyId())).hasSize(2);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    // Cause a real CHECK failure only at commit, after rotate's method body returns.
                    ReflectionTestUtils.setField(saved.getFamily(), "revokedAt", NOW.minusSeconds(1));
                }
            });
            return saved;
        }).when(tokens).saveAndFlush(any());
        assertThatThrownBy(() -> refresh.rotate(initial.credential())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"account-role", "family-revoked", "token-used"})
    void currentLocksRefreshAlreadyManagedAccountFamilyAndToken(String changed) {
        var initial = issueAccount();
        UUID tokenId = (UUID) tokenRows(initial.familyId()).getFirst().get("ID");
        // Keep preloaded state on this thread without wrapping rotate in an outer transaction.
        var managed = entityManagerFactory.createEntityManager();
        TransactionSynchronizationManager.bindResource(entityManagerFactory, new EntityManagerHolder(managed));
        try {
            var staleAccount = entityManager.find(Account.class, accountId);
            var staleFamily = entityManager.find(AuthSession.class, initial.familyId());
            var staleToken = entityManager.find(RefreshToken.class, tokenId);
            switch (changed) {
                case "account-role" -> jdbc.update("UPDATE accounts SET role = 'ADMIN', revision = revision + 1 WHERE id = ?", accountId);
                case "family-revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at = ?, revision = revision + 1 WHERE id = ?", NOW, initial.familyId());
                case "token-used" -> jdbc.update("UPDATE refresh_tokens SET used_at = ? WHERE id = ?", NOW, tokenId);
                default -> throw new IllegalArgumentException(changed);
            }
            assertThat(staleAccount.getRole()).isEqualTo(AccountRole.PLAYER);
            assertThat(staleFamily.getRevokedAt()).isNull();
            assertThat(staleToken.getUsedAt()).isNull();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var before = snapshot();
            var result = refresh.rotate(initial.credential());
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (changed.equals("account-role")) {
                var principal = (PlayerPrincipal) new PlayerPrincipalConverter(clock)
                        .convert(decoder.decode(result.orElseThrow().accessToken().value())).getPrincipal();
                assertThat(principal.role()).isEqualTo(AccountRole.ADMIN);
                assertPreservedExcept(before, "refresh_tokens");
            } else {
                assertThat(result).isEmpty();
                assertThat(tokenRows(initial.familyId())).hasSize(1);
                if (changed.equals("family-revoked")) assertThat(snapshot()).isEqualTo(before);
                else {
                    assertThat(jdbc.queryForObject("SELECT revoked_at FROM auth_sessions WHERE id = ?", OffsetDateTime.class,
                            initial.familyId()).toInstant()).isEqualTo(NOW);
                    assertPreservedExcept(before, "auth_sessions");
                }
            }
        } finally {
            TransactionSynchronizationManager.unbindResourceIfPossible(entityManagerFactory);
            managed.close();
        }
    }

    @Test
    void concurrentOldTokenUseHasOneWinnerThenCommitsRevocationIncludingItsSuccessor() throws Exception {
        var initial = issueAccount();
        var before = snapshot();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            var saved = invocation.callRealMethod();
            entered.countDown();
            awaitLatch(release);
            return saved;
        }).when(tokens).saveAndFlush(any());
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> refresh.rotate(initial.credential()));
            awaitLatch(entered);
            var second = executor.submit(() -> refresh.rotate(initial.credential()));
            awaitBlockedTransaction();
            assertThat(second.isDone()).isFalse();
            release.countDown();
            var winner = first.get(10, TimeUnit.SECONDS).orElseThrow();
            var denied = second.get(10, TimeUnit.SECONDS);
            // Convert denial outside the service transaction, exactly as future HTTP must.
            assertError(() -> denied.orElseThrow(() -> new AppException(ErrorCode.INVALID_REFRESH_TOKEN)),
                    ErrorCode.INVALID_REFRESH_TOKEN);
            assertThat(jdbc.queryForObject("SELECT revoked_at FROM auth_sessions WHERE id = ?", OffsetDateTime.class,
                    initial.familyId()).toInstant()).isEqualTo(NOW);
            var rows = tokenRows(initial.familyId());
            assertThat(rows).hasSize(2);
            assertThat(rows.getFirst().get("USED_AT")).isNotNull();
            assertThat(rows.get(1).get("USED_AT")).isNull();
            assertThat(rows.get(1).get("CREDENTIAL_HASH")).isEqualTo(credentials.hash(winner.refreshCredential()));
            assertPreservedExcept(before, "auth_sessions", "refresh_tokens");
            assertThat(jdbc.queryForObject("SELECT revoked_at FROM auth_sessions WHERE id = ?", OffsetDateTime.class,
                    guestFamilyId)).isNull();
            var revoked = snapshot();
            assertThat(refresh.rotate(winner.refreshCredential())).isEmpty();
            assertThat(snapshot()).isEqualTo(revoked);
            // Revocation does not invalidate previously issued stateless access JWTs.
            assertThat(decoder.decode(winner.accessToken().value()).getSubject()).isEqualTo(playerId.toString());
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Initial issueAccount() {
        return transaction().execute(status -> {
            var loggedIn = login.login(EMAIL, PASSWORD);
            var issued = issuance.issueInitial(playerId, loggedIn.authSessionId());
            return new Initial(loggedIn.authSessionId(), issued.credential(), issued.expiresAt());
        });
    }

    private record Initial(UUID familyId, String credential, Instant expiresAt) {
        @Override
        public String toString() { return "Initial[credential=[REDACTED]]"; }
    }

    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(transactions);
        transaction.setTimeout(15);
        return transaction;
    }

    private List<Map<String, Object>> tokenRows(UUID familyId) {
        return jdbc.queryForList("SELECT * FROM refresh_tokens WHERE family_id = ? ORDER BY generation", familyId);
    }

    private Instant instant(Object value) {
        return ((OffsetDateTime) value).toInstant();
    }

    private void awaitBlockedTransaction() {
        await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
    }

    private void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted test synchronization", exception);
        }
    }

    private void assertError(Runnable action, ErrorCode code) {
        var error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).hasMessage(code.getMessage()).hasNoCause();
        assertThat(error.getErrorCode()).isEqualTo(code);
    }

    private void assertPreservedExcept(Map<String, List<Map<String, Object>>> before, String... changedTables) {
        var after = snapshot();
        for (String table : before.keySet()) {
            if (!List.of(changedTables).contains(table)) assertThat(after.get(table)).as("preserved %s", table).isEqualTo(before.get(table));
        }
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }
}

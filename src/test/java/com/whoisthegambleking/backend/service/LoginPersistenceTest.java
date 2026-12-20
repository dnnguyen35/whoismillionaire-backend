package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.GamblekingBackendApplication;
import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = {GamblekingBackendApplication.class, LoginPersistenceTest.TimeConfiguration.class})
@ActiveProfiles("test")
@MockitoSpyBean(types = AccessTokenService.class)
class LoginPersistenceTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:login-acceptance-" + UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-06T11:00:00.123456Z");
    private static final Instant EARLIER = NOW.minusSeconds(3600);
    private static final String EMAIL = "login@example.test";
    private static final String PASSWORD = " Exact mật khẩu đăng nhập ";
    private static final List<String> TABLES = List.of("accounts", "players", "auth_sessions", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    private final LoginService login;
    private final LoginIdentityRepository identities;
    private final AuthSessionRepository sessions;
    private final PlayerRepository players;
    private final AccountRepository accounts;
    private final PasswordEncoder encoder;
    private final AccessTokenService tokens;
    private final JwtDecoder decoder;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactions;
    private final Clock clock;
    private final AuthProperties auth;
    private UUID accountId;
    private UUID playerId;

    @Autowired
    LoginPersistenceTest(LoginService login, LoginIdentityRepository identities, AuthSessionRepository sessions,
                         PlayerRepository players, AccountRepository accounts, PasswordEncoder encoder,
                         AccessTokenService tokens, JwtDecoder decoder, JdbcTemplate jdbc, EntityManager entityManager,
                         PlatformTransactionManager transactions, Clock clock, AuthProperties auth) {
        this.login = login;
        this.identities = identities;
        this.sessions = sessions;
        this.players = players;
        this.accounts = accounts;
        this.encoder = encoder;
        this.tokens = tokens;
        this.decoder = decoder;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.transactions = transactions;
        this.clock = clock;
        this.auth = auth;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration {
        @Bean
        @Primary
        Clock loginClock() {
            Clock clock = mock(Clock.class);
            when(clock.instant()).thenReturn(NOW);
            when(clock.getZone()).thenReturn(ZoneOffset.UTC);
            return clock;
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
        for (String table : List.of("auth_sessions", "players", "accounts", "admin_audit_logs", "question_versions",
                "questions", "subcategories", "categories")) {
            jdbc.update("DELETE FROM " + table);
        }
        var account = accounts.saveAndFlush(new Account(EMAIL, encoder.encode(PASSWORD), AccountRole.PLAYER, EARLIER));
        var player = new Player("Login player", AvatarCode.AVATAR_01, EARLIER);
        player.linkAccount(account, EARLIER);
        accountId = account.getId();
        playerId = players.saveAndFlush(player).getId();
        var guest = players.saveAndFlush(new Player("Existing guest", AvatarCode.AVATAR_02, EARLIER));
        sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, EARLIER, NOW.plusSeconds(3600)));
        jdbc.update("INSERT INTO categories(code) VALUES ('LOGIN_PRESERVE')");
    }

    @Test
    void committedLoginsCreateIndependentFamiliesBoundToSignedTypedPrincipals() {
        var before = snapshot();
        var first = login.login(" Login@EXAMPLE.TEST ", PASSWORD);
        var second = login.login(EMAIL, PASSWORD);
        assertThat(second.authSessionId()).isNotEqualTo(first.authSessionId());
        assertThat(sessions.count()).isEqualTo(3);
        for (var result : List.of(first, second)) {
            var stored = sessions.findByIdAndPlayerId(result.authSessionId(), playerId).orElseThrow();
            assertThat(stored.getId().version()).isEqualTo(7);
            assertThat(stored.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
            assertThat(stored.getCreatedAt()).isEqualTo(NOW);
            assertThat(stored.getExpiresAt()).isEqualTo(NOW.plus(auth.familyLifetime()));
            assertThat(stored.getRevokedAt()).isNull();
            assertThat(result.player().playerId()).isEqualTo(playerId);
            var jwt = decoder.decode(result.accessToken().value());
            var authentication = new PlayerPrincipalConverter(clock).convert(jwt);
            var principal = (PlayerPrincipal) authentication.getPrincipal();
            assertThat(principal.playerId()).isEqualTo(playerId);
            assertThat(principal.accountId()).isEqualTo(accountId);
            assertThat(principal.authSessionId()).isEqualTo(stored.getId());
            assertThat(principal.principalType()).isEqualTo(PrincipalType.ACCOUNT);
            assertThat(authentication.getName()).isEqualTo(playerId.toString());
            assertThat(authentication.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_PLAYER");
            assertThat(jwt.getExpiresAt()).isEqualTo(result.accessToken().expiresAt());
        }
        var after = snapshot();
        for (String table : before.keySet()) {
            if (table.equals("auth_sessions")) assertThat(after.get(table)).containsAll(before.get(table));
            else assertThat(after.get(table)).as("preserved %s", table).isEqualTo(before.get(table));
        }
    }

    @Test
    void reloadedFamilyBoundsIssuanceAndDecoderRejectsAtExactExpiry() {
        var result = login.login(EMAIL, PASSWORD);
        Instant deadline = result.sessionExpiresAt();
        when(clock.instant()).thenReturn(deadline.minusSeconds(2));
        var limited = transaction().execute(status -> {
            var player = identities.lockCurrentPlayer(playerId).orElseThrow();
            identities.lockCurrentAccount(accountId).orElseThrow();
            var session = sessions.findLockedByIdAndPlayerId(result.authSessionId(), playerId).orElseThrow();
            return tokens.issue(player, session);
        });
        Instant expected = Instant.ofEpochSecond(deadline.getEpochSecond());
        assertThat(limited.expiresAt()).isEqualTo(expected);
        assertThat(decoder.decode(limited.value()).getExpiresAt()).isEqualTo(expected);
        when(clock.instant()).thenReturn(expected);
        assertThatThrownBy(() -> decoder.decode(limited.value())).isInstanceOf(JwtException.class);
        when(clock.instant()).thenReturn(deadline);
        transaction().executeWithoutResult(status -> {
            var player = identities.lockCurrentPlayer(playerId).orElseThrow();
            identities.lockCurrentAccount(accountId).orElseThrow();
            var session = sessions.findLockedByIdAndPlayerId(result.authSessionId(), playerId).orElseThrow();
            assertError(() -> tokens.issue(player, session), ErrorCode.UNAUTHENTICATED);
        });
    }

    @Test
    void signingFailureRollsBackAlreadyFlushedFamilyAndPreservesExistingRows() {
        var before = snapshot();
        doAnswer(invocation -> {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isEqualTo(2);
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }).when(tokens).issue(any(), any());
        assertError(() -> login.login(EMAIL, PASSWORD), ErrorCode.INTERNAL_ERROR);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void lateDatabaseFailureRollsBackSuccessfulJoinedLogin() {
        var before = snapshot();
        assertThatThrownBy(() -> transaction().executeWithoutResult(status -> {
            var result = login.login(EMAIL, PASSWORD);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isEqualTo(2);
            var session = entityManager.find(AuthSession.class, result.authSessionId());
            ReflectionTestUtils.setField(session, "revokedAt", NOW.minusSeconds(1));
            // Flush occurs at commit, after the login method has returned its result.
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void preManagedAccountUsesFreshPasswordAndRoleAfterIndependentCommit() {
        String changedPassword = "New exact password with spaces ";
        String changedHash = encoder.encode(changedPassword);
        var result = transaction().execute(status -> {
            var player = entityManager.find(Player.class, playerId);
            var stale = player.getAccount();
            assertThat(stale.getRole()).isEqualTo(AccountRole.PLAYER);
            String oldHash = stale.getPasswordHash();
            independently(() -> {
                jdbc.update("UPDATE accounts SET password_hash = ?, role = 'ADMIN', revision = revision + 1 WHERE id = ?",
                        changedHash, accountId);
                jdbc.update("UPDATE players SET nickname = 'Current profile', revision = revision + 1 WHERE id = ?", playerId);
            });
            assertThat(stale.getPasswordHash()).isEqualTo(oldHash);
            assertThat(player.getNickname()).isEqualTo("Login player");
            return login.login(EMAIL, changedPassword);
        });
        var principal = (PlayerPrincipal) new PlayerPrincipalConverter(clock)
                .convert(decoder.decode(result.accessToken().value())).getPrincipal();
        assertThat(principal.role()).isEqualTo(AccountRole.ADMIN);
        assertThat(principal.accountId()).isEqualTo(accountId);
        assertThat(result.player().nickname()).isEqualTo("Current profile");
        assertThat(sessions.findByIdAndPlayerId(result.authSessionId(), playerId)).isPresent();
    }

    @Test
    void preManagedLockedAccountIsRefreshedAndDeniedWithoutCreatingFamily() {
        var before = snapshot();
        assertError(() -> transaction().executeWithoutResult(status -> {
            var stale = entityManager.find(Account.class, accountId);
            assertThat(stale.getStatus().name()).isEqualTo("ACTIVE");
            independently(() -> jdbc.update("UPDATE accounts SET status = 'LOCKED', revision = revision + 1 WHERE id = ?", accountId));
            assertThat(stale.getStatus().name()).isEqualTo("ACTIVE");
            login.login(EMAIL, PASSWORD);
        }), ErrorCode.INVALID_CREDENTIALS);
        assertThat(snapshot().get("auth_sessions")).isEqualTo(before.get("auth_sessions"));
        assertThat(jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, accountId)).isEqualTo("LOCKED");
    }

    @Test
    void preManagedPlayerCannotUseAnAccountLinkRemovedByIndependentCommit() {
        var before = snapshot();
        assertError(() -> transaction().executeWithoutResult(status -> {
            var stale = entityManager.find(Player.class, playerId);
            assertThat(stale.getAccount().getId()).isEqualTo(accountId);
            independently(() -> jdbc.update("UPDATE players SET account_id = NULL, revision = revision + 1 WHERE id = ?", playerId));
            assertThat(stale.getAccount().getId()).isEqualTo(accountId);
            // Discovery by email now sees the committed unlink and cannot reuse the stale player.
            login.login(EMAIL, PASSWORD);
        }), ErrorCode.INVALID_CREDENTIALS);
        assertThat(snapshot().get("auth_sessions")).isEqualTo(before.get("auth_sessions"));
        assertThat(jdbc.queryForObject("SELECT account_id FROM players WHERE id = ?", UUID.class, playerId)).isNull();
    }

    @Test
    void loginWaitsForAccountLockThenRechecksCommittedLockState() throws Exception {
        var before = snapshot();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var holder = executor.submit(() -> transaction().executeWithoutResult(status -> {
                identities.lockCurrentAccount(accountId).orElseThrow();
                locked.countDown();
                awaitLatch(release);
                jdbc.update("UPDATE accounts SET status = 'LOCKED', revision = revision + 1 WHERE id = ?", accountId);
            }));
            awaitLatch(locked);
            var contender = executor.submit(() -> catchThrowableOfType(AppException.class, () -> login.login(EMAIL, PASSWORD)));
            await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            assertThat(contender.isDone()).isFalse();
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            assertThat(contender.get(10, TimeUnit.SECONDS).getErrorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
            assertThat(snapshot().get("auth_sessions")).isEqualTo(before.get("auth_sessions"));
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(transactions);
        transaction.setTimeout(15);
        return transaction;
    }

    private void independently(Runnable action) {
        var transaction = transaction();
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.executeWithoutResult(status -> action.run());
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
        AppException error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).hasMessage(code.getMessage()).hasNoCause();
        assertThat(error.getErrorCode()).isEqualTo(code);
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }
}

package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.GamblekingBackendApplication;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInstance;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = {GamblekingBackendApplication.class, RegistrationPersistenceSupport.Config.class})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class RegistrationPersistenceSupport {
    static final Instant NOW = Instant.parse("2026-12-06T09:00:00.123456Z");
    static final Instant EARLIER = NOW.minusSeconds(3600);
    static final String PASSWORD = " Exact mật khẩu đăng ký ";
    private static final String DATABASE_URL = "jdbc:h2:mem:registration-persistence-" + UUID.randomUUID();
    private static final List<String> TABLES = List.of("accounts", "players", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    final AccountRegistrationService registration;
    final GuestUpgradeService upgrades;
    final PlayerRepository players;
    final AccountRepository accounts;
    final JdbcTemplate jdbc;
    final TransactionTemplate transaction;
    final GatedEncoder encoder;
    UUID guestId;

    RegistrationPersistenceSupport(AccountRegistrationService registration, GuestUpgradeService upgrades,
                                   PlayerRepository players, AccountRepository accounts, JdbcTemplate jdbc,
                                   PlatformTransactionManager transactions, GatedEncoder encoder) {
        this.registration = registration;
        this.upgrades = upgrades;
        this.players = players;
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setTimeout(15);
        this.encoder = encoder;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean
        @Primary
        Clock registrationPersistenceClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        @Primary
        GatedEncoder gatedEncoder(@Qualifier("passwordEncoder") PasswordEncoder delegate) {
            return new GatedEncoder(delegate);
        }
    }

    // Test-only synchronization around the real production encoder, never fake hashes.
    static class GatedEncoder implements PasswordEncoder {
        private final PasswordEncoder delegate;
        volatile Runnable beforeEncode = () -> {};

        GatedEncoder(PasswordEncoder delegate) {
            this.delegate = delegate;
        }

        @Override
        public String encode(CharSequence secret) {
            beforeEncode.run();
            return delegate.encode(secret);
        }

        @Override
        public boolean matches(CharSequence secret, String hash) {
            return delegate.matches(secret, hash);
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET LOCK_TIMEOUT 5000");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "6");
    }

    @BeforeAll
    void startupHasNoAutomaticAccountsAndServicesAreProxied() {
        assertIsolated();
        assertThat(accounts.count()).isZero();
        assertThat(players.count()).isZero();
        assertThat(AopUtils.isAopProxy(registration)).isTrue();
        assertThat(AopUtils.isAopProxy(upgrades)).isTrue();
    }

    @BeforeEach
    void seedGuardedDisposableDatabase() {
        assertIsolated();
        encoder.beforeEncode = () -> {};
        for (String table : List.of("admin_audit_logs", "question_versions", "questions",
                "subcategories", "categories", "players", "accounts")) {
            jdbc.update("DELETE FROM " + table);
        }
        var existing = accounts.saveAndFlush(new Account("existing@example.test", "fixture-encoded-hash",
                AccountRole.ADMIN, EARLIER));
        var linked = new Player("Existing account", AvatarCode.AVATAR_02, EARLIER);
        linked.linkAccount(existing, EARLIER);
        players.saveAndFlush(linked);
        guestId = players.saveAndFlush(new Player("Existing guest", AvatarCode.AVATAR_12, EARLIER)).getId();
        jdbc.update("INSERT INTO categories(code) VALUES ('F125_CATEGORY')");
        Long category = jdbc.queryForObject("SELECT id FROM categories", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?, 'F125_SUBCATEGORY')", category);
        Long subcategory = jdbc.queryForObject("SELECT id FROM subcategories", Long.class);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F125_SEED','ACTIVE',1,?,?)",
                EARLIER, EARLIER);
        Long question = jdbc.queryForObject("SELECT id FROM questions", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,
                region,question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'GLOBAL','Fixture question','One','Two','Three','Four','A',
                'Fixture explanation','fixture_concept',?,?)
                """, UuidCreator.getTimeOrderedEpoch(EARLIER), question, category, subcategory, "a".repeat(64), EARLIER);
        jdbc.update("INSERT INTO admin_audit_logs(id,actor_id,action,target_id,summary,created_at) VALUES (?,'fixture','FIXTURE','fixture','Preserve me',?)",
                UuidCreator.getTimeOrderedEpoch(EARLIER), EARLIER);
    }

    void assertIsolated() {
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }

    Map<String, Object> playerRow(UUID id) {
        return jdbc.queryForMap("SELECT * FROM players WHERE id = ?", id);
    }

    UUID accountId(UUID playerId) {
        return (UUID) playerRow(playerId).get("ACCOUNT_ID");
    }

    void assertStoredAccount(UUID id, String email) {
        var row = jdbc.queryForMap("SELECT * FROM accounts WHERE id = ?", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(row.get("EMAIL")).isEqualTo(email);
        assertThat(row.get("ROLE")).isEqualTo("PLAYER");
        assertThat(row.get("STATUS")).isEqualTo("ACTIVE");
        assertThat(row.get("REVISION")).isEqualTo(0L);
        for (String field : List.of("CREATED_AT", "UPDATED_AT", "PASSWORD_CHANGED_AT")) {
            assertThat(((OffsetDateTime) row.get(field)).toInstant()).isEqualTo(NOW);
        }
        String hash = (String) row.get("PASSWORD_HASH");
        assertThat(hash).startsWith("{argon2id}$argon2id$").hasSizeLessThanOrEqualTo(255);
        assertThat(encoder.matches(PASSWORD, hash)).isTrue();
        assertThat(encoder.matches("wrong password", hash)).isFalse();
        assertThat(encoder.matches(PASSWORD.strip(), hash)).isFalse();
    }

    void assertStoredProfile(PlayerProfileResponse response) {
        var row = playerRow(response.playerId());
        assertThat(row.get("NICKNAME")).isEqualTo(response.nickname());
        assertThat(row.get("AVATAR_CODE")).isEqualTo(response.avatarCode().name());
        assertThat(((OffsetDateTime) row.get("CREATED_AT")).toInstant()).isEqualTo(response.createdAt());
        assertThat(((OffsetDateTime) row.get("UPDATED_AT")).toInstant()).isEqualTo(response.updatedAt());
    }

    void assertPreservedExcept(Map<String, List<Map<String, Object>>> before, Set<UUID> addedAccounts,
                               Set<UUID> addedPlayers, Set<UUID> changedPlayers) {
        var after = snapshot();
        assertThat(after.get("accounts")).hasSize(before.get("accounts").size() + addedAccounts.size());
        assertThat(after.get("players")).hasSize(before.get("players").size() + addedPlayers.size());
        var excludedPlayers = new HashSet<>(addedPlayers);
        excludedPlayers.addAll(changedPlayers);
        for (String table : before.keySet()) {
            Set<UUID> excluded = table.equals("accounts") ? addedAccounts
                    : table.equals("players") ? excludedPlayers : Set.of();
            assertThat(after.get(table).stream().filter(row -> excluded.isEmpty() || !excluded.contains(row.get("ID"))).toList())
                    .as("preserved %s", table)
                    .isEqualTo(before.get(table).stream().filter(row -> excluded.isEmpty() || !excluded.contains(row.get("ID"))).toList());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts a LEFT JOIN players p ON p.account_id = a.id WHERE p.id IS NULL",
                Integer.class)).isZero();
    }

    void assertError(Throwable error, ErrorCode code) {
        assertThat(error).isInstanceOf(AppException.class);
        var app = (AppException) error;
        assertThat(app.getErrorCode()).isEqualTo(code);
        assertThat(app.getMessage()).isEqualTo(code.getMessage());
        assertThat(app.getCause()).isNull();
    }

    List<Object> race(Callable<PlayerProfileResponse> first, Callable<PlayerProfileResponse> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        encoder.beforeEncode = () -> {
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (Exception exception) {
                throw new IllegalStateException("Test contenders did not reach encoding together", exception);
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var left = executor.submit(() -> outcome(first));
            var right = executor.submit(() -> outcome(second));
            return List.of(left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS));
        } finally {
            encoder.beforeEncode = () -> {};
            stop(executor);
        }
    }

    Object outcome(Callable<PlayerProfileResponse> call) throws Exception {
        try {
            return call.call();
        } catch (AppException error) {
            return error;
        }
    }

    void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("test synchronization").isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted test synchronization", exception);
        }
    }

    void awaitBlockedConnection() {
        await().atMost(3, TimeUnit.SECONDS).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",
                        Integer.class)).isPositive());
    }

    void stop(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).as("all test workers stopped").isTrue();
    }
}

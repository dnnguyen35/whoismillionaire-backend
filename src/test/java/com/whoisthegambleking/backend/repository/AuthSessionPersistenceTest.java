package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthSessionPersistenceTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:auth-session-persistence-" + UUID.randomUUID();
    private static final Instant NOW = Clock.fixed(Instant.parse("2026-12-06T10:00:00.123456Z"), ZoneOffset.UTC).instant();
    private static final Instant EXPIRY = NOW.plusSeconds(7 * 86400);
    private static final List<String> TABLES = List.of("accounts", "players", "auth_sessions", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    private final AuthSessionRepository sessions;
    private final PlayerRepository players;
    private final AccountRepository accounts;
    private final JdbcTemplate jdbc;
    private final EntityManagerFactory entityManagers;
    private final TransactionTemplate transaction;
    private Player guest;
    private Player otherGuest;
    private Player registered;

    @Autowired
    AuthSessionPersistenceTest(AuthSessionRepository sessions, PlayerRepository players,
                               AccountRepository accounts, JdbcTemplate jdbc,
                               EntityManagerFactory entityManagers, PlatformTransactionManager transactions) {
        this.sessions = sessions;
        this.players = players;
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.entityManagers = entityManagers;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setTimeout(15);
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
    void startupDoesNotCreateSessionsPlayersOrAccounts() {
        assertIsolated();
        assertThat(sessions.count()).isZero();
        assertThat(players.count()).isZero();
        assertThat(accounts.count()).isZero();
    }

    @BeforeEach
    void prepareOnlyTheDisposableDatabase() {
        assertIsolated();
        jdbc.update("DELETE FROM auth_sessions");
        jdbc.update("DELETE FROM players");
        jdbc.update("DELETE FROM accounts");
        jdbc.update("DELETE FROM categories");
        Instant earlier = NOW.minusSeconds(3600);
        var account = accounts.saveAndFlush(new Account("private@example.test", "fixture-encoded-hash", AccountRole.PLAYER, earlier));
        registered = new Player("Private account profile", AvatarCode.AVATAR_02, earlier);
        registered.linkAccount(account, earlier);
        registered = players.saveAndFlush(registered);
        guest = players.saveAndFlush(new Player("Private guest profile", AvatarCode.AVATAR_01, earlier));
        otherGuest = players.saveAndFlush(new Player("Other guest profile", AvatarCode.AVATAR_03, earlier));
        jdbc.update("INSERT INTO categories(code) VALUES ('PRESERVE_SESSION_FIXTURE')");
    }

    @ParameterizedTest
    @EnumSource(PrincipalType.class)
    void roundTripsAllFieldsAndIndependentFamiliesForTheSameOwner(PrincipalType kind) {
        var before = snapshot();
        Player owner = kind == PrincipalType.GUEST ? guest : registered;
        var first = sessions.saveAndFlush(new AuthSession(owner, kind, NOW, EXPIRY));
        var second = sessions.saveAndFlush(new AuthSession(owner, kind, NOW, EXPIRY));
        assertThat(first.getId()).isNotEqualTo(second.getId());
        transaction.executeWithoutResult(status -> {
            for (var expected : List.of(first, second)) {
                var stored = sessions.findByIdAndPlayerId(expected.getId(), owner.getId()).orElseThrow();
                assertThat(stored.getId()).isEqualTo(expected.getId());
                assertThat(stored.getId().version()).isEqualTo(7);
                assertThat(stored.getId().variant()).isEqualTo(2);
                assertThat(stored.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
                assertThat(stored.getPrincipalType()).isEqualTo(kind);
                assertThat(stored.getPlayer().getId()).isEqualTo(owner.getId());
                assertThat(stored.getCreatedAt()).isEqualTo(NOW);
                assertThat(stored.getExpiresAt()).isEqualTo(EXPIRY);
                assertThat(stored.getRevokedAt()).isNull();
                assertThat(stored.getRevision()).isZero();
            }
        });
        for (var stored : jdbc.queryForList("SELECT * FROM auth_sessions ORDER BY id")) {
            assertThat(stored.get("PRINCIPAL_TYPE")).isEqualTo(kind.name());
            assertThat(((OffsetDateTime) stored.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
            assertThat(((OffsetDateTime) stored.get("EXPIRES_AT")).toInstant()).isEqualTo(EXPIRY);
        }
        assertUnrelatedRowsPreserved(before);
    }

    @Test
    void ownerRelationAndStringRepresentationRemainLazyAndPrivate() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        transaction.executeWithoutResult(status -> {
            var loaded = sessions.findById(saved.getId()).orElseThrow();
            assertThat(Hibernate.isInitialized(loaded.getPlayer())).isFalse();
            assertThat(loaded.getPlayer().getId()).isEqualTo(guest.getId());
            assertThat(loaded.toString()).doesNotContain(guest.getNickname(), "private@example.test", "fixture-encoded-hash");
            assertThat(Hibernate.isInitialized(loaded.getPlayer())).isFalse();
            assertThat(loaded.getPlayer().getNickname()).isEqualTo(guest.getNickname());
            assertThat(Hibernate.isInitialized(loaded.getPlayer())).isTrue();
        });
    }

    @Test
    void ownedQueriesRejectWrongOrMissingIdentityWithoutWrites() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        UUID missing = UUID.fromString("00000000-0000-0000-0000-000000000001");
        assertThat(sessions.findByIdAndPlayerId(saved.getId(), otherGuest.getId())).isEmpty();
        assertThat(sessions.findByIdAndPlayerId(missing, guest.getId())).isEmpty();
        transaction.executeWithoutResult(status -> {
            assertThat(sessions.findLockedByIdAndPlayerId(saved.getId(), otherGuest.getId())).isEmpty();
            assertThat(sessions.findLockedByIdAndPlayerId(missing, guest.getId())).isEmpty();
            assertThat(sessions.findLockedByIdAndPlayerId(saved.getId(), guest.getId())).isPresent();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void reloadedSessionUsesStrictExpiryWithoutAutomaticallyChangingStoredState() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        transaction.executeWithoutResult(status -> {
            var loaded = sessions.findById(saved.getId()).orElseThrow();
            assertThat(loaded.isActive(NOW.minusNanos(1))).isFalse();
            assertThat(loaded.isActive(NOW)).isTrue();
            assertThat(loaded.isActive(EXPIRY.minusNanos(1))).isTrue();
            assertThat(loaded.isActive(EXPIRY)).isFalse();
            assertThat(loaded.isActive(EXPIRY.plusSeconds(1))).isFalse();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void revocationCommitsOnceAndRepeatedCallsDoNotAdvanceTimestampOrRevision() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        transaction.executeWithoutResult(status -> sessions.findById(saved.getId()).orElseThrow().revoke(NOW.plusSeconds(1)));
        var before = snapshot();
        transaction.executeWithoutResult(status -> {
            var loaded = sessions.findById(saved.getId()).orElseThrow();
            assertThat(loaded.getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(loaded.getRevision()).isEqualTo(1);
            assertThat(loaded.isActive(NOW.plusSeconds(2))).isFalse();
            loaded.revoke(NOW.plusSeconds(2));
            sessions.flush();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void immutableOwnerKindCreationAndDeadlineCannotBeUpdatedThroughJpa() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        transaction.executeWithoutResult(status -> {
            var loaded = sessions.findById(saved.getId()).orElseThrow();
            // Bypass the public API only to prove updatable=false is effective in SQL.
            ReflectionTestUtils.setField(loaded, "player", players.findById(otherGuest.getId()).orElseThrow());
            ReflectionTestUtils.setField(loaded, "principalType", PrincipalType.ACCOUNT);
            ReflectionTestUtils.setField(loaded, "createdAt", NOW.minusSeconds(10));
            ReflectionTestUtils.setField(loaded, "expiresAt", EXPIRY.plusSeconds(10));
            loaded.revoke(NOW.plusSeconds(1));
        });
        transaction.executeWithoutResult(status -> {
            var loaded = sessions.findById(saved.getId()).orElseThrow();
            assertThat(loaded.getPlayer().getId()).isEqualTo(guest.getId());
            assertThat(loaded.getPrincipalType()).isEqualTo(PrincipalType.GUEST);
            assertThat(loaded.getCreatedAt()).isEqualTo(NOW);
            assertThat(loaded.getExpiresAt()).isEqualTo(EXPIRY);
            assertThat(loaded.getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(loaded.getRevision()).isEqualTo(1);
        });
        assertUnrelatedRowsPreserved(before);
    }

    @Test
    void legacyPlayerUuidSurvivesSessionPersistence() {
        UUID legacy = UUID.fromString("d1fab920-d2a5-4e55-82fa-ed113bf90f64");
        jdbc.update("UPDATE players SET id = ? WHERE id = ?", legacy, guest.getId());
        var before = snapshot();
        var owner = players.findById(legacy).orElseThrow();
        var saved = sessions.saveAndFlush(new AuthSession(owner, PrincipalType.GUEST, NOW, EXPIRY));
        transaction.executeWithoutResult(status -> {
            var loaded = sessions.findByIdAndPlayerId(saved.getId(), legacy).orElseThrow();
            assertThat(loaded.getPlayer().getId()).isEqualTo(legacy);
            assertThat(loaded.getPlayer().getId().version()).isEqualTo(4);
            assertThat(loaded.getId().version()).isEqualTo(7);
        });
        assertUnrelatedRowsPreserved(before);
    }

    @Test
    void sessionSaveDoesNotCascadeCreationOfAnUnpersistedPlayer() {
        var before = snapshot();
        var transientOwner = new Player("Not persisted", AvatarCode.AVATAR_01, NOW);
        assertThatThrownBy(() -> sessions.saveAndFlush(new AuthSession(transientOwner, PrincipalType.GUEST, NOW, EXPIRY)))
                .isInstanceOf(DataAccessException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void deletingReferencedPlayerIsRejectedWithoutCascadingSessions() {
        sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        assertThatThrownBy(() -> players.deleteById(guest.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void invalidExpiryBypassingConstructorIsStillRejectedByDatabase() {
        var before = snapshot();
        var invalid = new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY);
        ReflectionTestUtils.setField(invalid, "expiresAt", NOW);
        assertThatThrownBy(() -> sessions.saveAndFlush(invalid)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void callerRollbackRestoresFlushedRevocationAndRemovesInsertedSession() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            sessions.findById(saved.getId()).orElseThrow().revoke(NOW.plusSeconds(1));
            sessions.saveAndFlush(new AuthSession(otherGuest, PrincipalType.GUEST, NOW, EXPIRY));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT revision FROM auth_sessions WHERE id = ?", Long.class, saved.getId())).isEqualTo(1L);
            throw new IllegalStateException("Deliberate failure after session writes flush");
        })).isInstanceOf(IllegalStateException.class).hasMessageStartingWith("Deliberate failure");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void commitFailureDoesNotPersistRevocationOrIncrementRevision() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        jdbc.execute("ALTER TABLE auth_sessions ADD CONSTRAINT test_reject_revocation CHECK (revoked_at IS NULL)");
        try {
            assertThatThrownBy(() -> transaction.executeWithoutResult(status ->
                    sessions.findById(saved.getId()).orElseThrow().revoke(NOW.plusSeconds(1))))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE auth_sessions DROP CONSTRAINT test_reject_revocation");
        }
    }

    @Test
    void overlappingPersistenceContextsRejectStaleRevocationAndPreserveWinner() {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        try (var first = entityManagers.createEntityManager(); var second = entityManagers.createEntityManager()) {
            first.getTransaction().begin();
            second.getTransaction().begin();
            try {
                var winner = first.find(AuthSession.class, saved.getId());
                var stale = second.find(AuthSession.class, saved.getId());
                winner.revoke(NOW.plusSeconds(1));
                stale.revoke(NOW.plusSeconds(2));
                first.getTransaction().commit();
                var beforeStaleFlush = snapshot();
                assertThatThrownBy(second::flush).isInstanceOf(OptimisticLockException.class);
                second.getTransaction().rollback();
                assertThat(snapshot()).isEqualTo(beforeStaleFlush);
            } finally {
                if (first.getTransaction().isActive()) first.getTransaction().rollback();
                if (second.getTransaction().isActive()) second.getTransaction().rollback();
            }
        }
        var loaded = sessions.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(loaded.getRevision()).isEqualTo(1);
    }

    @Test
    void pessimisticQueryBlocksOverlappingRevocationThenObservesFirstTimestamp() throws Exception {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var holder = executor.submit(() -> transaction.executeWithoutResult(status -> {
                var loaded = sessions.findLockedByIdAndPlayerId(saved.getId(), guest.getId()).orElseThrow();
                loaded.revoke(NOW.plusSeconds(1));
                sessions.flush();
                locked.countDown();
                awaitLatch(release);
            }));
            awaitLatch(locked);
            var contender = executor.submit(() -> transaction.executeWithoutResult(status -> {
                var loaded = sessions.findLockedByIdAndPlayerId(saved.getId(), guest.getId()).orElseThrow();
                assertThat(loaded.getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
                loaded.revoke(NOW.plusSeconds(2));
            }));
            await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            release.countDown();
            holder.get(15, TimeUnit.SECONDS);
            contender.get(15, TimeUnit.SECONDS);
            assertThat(sessions.findById(saved.getId()).orElseThrow().getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(sessions.findById(saved.getId()).orElseThrow().getRevision()).isEqualTo(1);
            assertUnrelatedRowsPreserved(before);
        } finally {
            release.countDown();
            stop(executor);
        }
    }

    @Test
    void timedOutOwnedLockLeavesRowsUnchangedAndCanBeRetriedAfterRelease() throws Exception {
        var saved = sessions.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW, EXPIRY));
        var before = snapshot();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var holder = executor.submit(() -> transaction.executeWithoutResult(status -> {
                sessions.findLockedByIdAndPlayerId(saved.getId(), guest.getId()).orElseThrow();
                locked.countDown();
                awaitLatch(release);
            }));
            awaitLatch(locked);
            assertThatThrownBy(() -> transaction.executeWithoutResult(status ->
                    sessions.findLockedByIdAndPlayerId(saved.getId(), guest.getId())))
                    .isInstanceOf(PessimisticLockingFailureException.class);
            assertThat(snapshot()).isEqualTo(before);
            release.countDown();
            holder.get(15, TimeUnit.SECONDS);
            transaction.executeWithoutResult(status ->
                    sessions.findLockedByIdAndPlayerId(saved.getId(), guest.getId()).orElseThrow().revoke(NOW.plusSeconds(1)));
            assertThat(sessions.findById(saved.getId()).orElseThrow().getRevision()).isEqualTo(1);
            assertUnrelatedRowsPreserved(before);
        } finally {
            release.countDown();
            stop(executor);
        }
    }

    private void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("test synchronization").isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted test synchronization", exception);
        }
    }

    private void stop(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).as("test workers stopped").isTrue();
    }

    private void assertIsolated() {
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    private void assertUnrelatedRowsPreserved(Map<String, List<Map<String, Object>>> before) {
        var after = snapshot();
        for (String table : before.keySet()) {
            if (!table.equals("auth_sessions")) assertThat(after.get(table)).as(table).isEqualTo(before.get(table));
        }
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }
}

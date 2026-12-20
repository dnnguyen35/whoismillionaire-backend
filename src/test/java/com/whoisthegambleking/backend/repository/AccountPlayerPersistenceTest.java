package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AccountPlayerPersistenceTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:account-player-persistence-" + UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00.123456Z");
    private static final String HASH = "{bcrypt}encoded-test-fixture";
    private final AccountRepository accounts;
    private final PlayerRepository players;
    private final JdbcTemplate jdbc;
    private final EntityManagerFactory entityManagers;
    private final TransactionTemplate transaction;

    @Autowired
    AccountPlayerPersistenceTest(AccountRepository accounts, PlayerRepository players, JdbcTemplate jdbc,
                                 EntityManagerFactory entityManagers, PlatformTransactionManager transactions) {
        this.accounts = accounts;
        this.players = players;
        this.jdbc = jdbc;
        this.entityManagers = entityManagers;
        this.transaction = new TransactionTemplate(transactions);
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
    }

    @BeforeEach
    void cleanOnlyIsolatedDatabase() {
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        jdbc.update("DELETE FROM players");
        jdbc.update("DELETE FROM accounts");
    }

    @ParameterizedTest
    @EnumSource(AccountRole.class)
    void accountRoundTripPreservesEveryFieldAndEmailLookup(AccountRole role) {
        var original = new Account("player@example.test", HASH, role, NOW);
        transaction.executeWithoutResult(status -> accounts.saveAndFlush(original));

        transaction.executeWithoutResult(status -> {
            var stored = accounts.findByEmail(original.getEmail()).orElseThrow();
            assertThat(stored).usingRecursiveComparison().isEqualTo(original);
            assertThat(accounts.findById(original.getId())).containsSame(stored);
        });
        var row = jdbc.queryForMap("SELECT * FROM accounts WHERE id = ?", original.getId());
        assertThat(row.get("ROLE")).isEqualTo(role.name());
        assertThat(row.get("STATUS")).isEqualTo("ACTIVE");
        assertThat(((UUID) row.get("ID")).version()).isEqualTo(7);
        assertThat(((OffsetDateTime) row.get("PASSWORD_CHANGED_AT")).toInstant()).isEqualTo(NOW);
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void everyApprovedAvatarRoundTripsAsString(AvatarCode avatar) {
        var original = new Player("Người chơi", avatar, NOW);
        transaction.executeWithoutResult(status -> players.saveAndFlush(original));

        transaction.executeWithoutResult(status ->
                assertThat(players.findById(original.getId()).orElseThrow())
                        .usingRecursiveComparison().isEqualTo(original));
        assertThat(jdbc.queryForObject("SELECT avatar_code FROM players WHERE id = ?", String.class, original.getId()))
                .isEqualTo(avatar.name());
    }

    @Test
    void multipleGuestsMayShareNicknameAndHaveNullAccountLinks() {
        var first = guest();
        var second = guest();
        transaction.executeWithoutResult(status -> players.saveAllAndFlush(List.of(first, second)));

        transaction.executeWithoutResult(status -> {
            assertThat(players.findAll()).hasSize(2).allSatisfy(player -> {
                assertThat(player.getAccount()).isNull();
                assertThat(player.getNickname()).isEqualTo(first.getNickname());
            });
            assertThat(accounts.count()).isZero();
        });
        assertThat(first.getId()).isNotEqualTo(second.getId());
    }

    @Test
    void linkingInSeparateTransactionKeepsIdentityAndProfileAndIncrementsRevisionOnce() {
        var guest = guest();
        players.saveAndFlush(guest);
        var later = NOW.plusSeconds(60);
        var account = new Account("upgrade@example.test", HASH, AccountRole.PLAYER, later);

        transaction.executeWithoutResult(status -> {
            var stored = players.findById(guest.getId()).orElseThrow();
            stored.linkAccount(accounts.saveAndFlush(account), later);
            players.flush();
            assertThat(stored.getRevision()).isEqualTo(1);
        });

        transaction.executeWithoutResult(status -> {
            var stored = players.findByAccountId(account.getId()).orElseThrow();
            assertThat(stored.getId()).isEqualTo(guest.getId());
            assertThat(stored.getCreatedAt()).isEqualTo(NOW);
            assertThat(stored.getUpdatedAt()).isEqualTo(later);
            assertThat(stored.getNickname()).isEqualTo(guest.getNickname());
            assertThat(stored.getAvatarCode()).isEqualTo(guest.getAvatarCode());
            assertThat(stored.getRevision()).isEqualTo(1);
            assertThat(stored.getAccount().getId()).isEqualTo(account.getId());
        });
        var before = snapshot();
        transaction.executeWithoutResult(status -> players.findById(guest.getId()).orElseThrow());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void linkedAccountIsLazyAndLoadingProfileDoesNotReadCredentials() {
        var account = accounts.saveAndFlush(account("lazy@example.test"));
        var player = guest();
        player.linkAccount(account, NOW);
        players.saveAndFlush(player);

        transaction.executeWithoutResult(status -> {
            var stored = players.findById(player.getId()).orElseThrow();
            assertThat(Hibernate.isInitialized(stored.getAccount())).isFalse();
            assertThat(stored.getAccount().getId()).isEqualTo(account.getId());
            assertThat(Hibernate.isInitialized(stored.getAccount())).isFalse();
            assertThat(stored.getAccount().getEmail()).isEqualTo("lazy@example.test");
            assertThat(Hibernate.isInitialized(stored.getAccount())).isTrue();
        });
    }

    @Test
    void failedUpgradeRollsBackAccountInsertAndFlushedPlayerLink() {
        var player = players.saveAndFlush(guest());
        var before = snapshot();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var account = accounts.saveAndFlush(account("rollback@example.test"));
            players.findById(player.getId()).orElseThrow().linkAccount(account, NOW.plusSeconds(1));
            players.flush();
            throw new IllegalStateException("Deliberate rollback after both writes");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Deliberate rollback after both writes");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(accounts.findByEmail("rollback@example.test")).isEmpty();
        assertThat(players.findById(player.getId()).orElseThrow().getAccount()).isNull();
    }

    @Test
    void missingLookupsAreEmptyAndReadOnly() {
        var before = snapshot();
        assertThat(accounts.findByEmail("missing@example.test")).isEmpty();
        assertThat(accounts.findById(UUID.randomUUID())).isEmpty();
        assertThat(players.findById(UUID.randomUUID())).isEmpty();
        assertThat(players.findByAccountId(UUID.randomUUID())).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void overlappingTransactionsRejectStaleWritesWithoutOverwritingWinner(boolean updateAccount) {
        var firstAccount = accounts.saveAndFlush(account("first@example.test"));
        var secondAccount = accounts.saveAndFlush(account("second@example.test"));
        var player = players.saveAndFlush(guest());
        // Two independently managed persistence contexts read the same revision before
        // either writes. Commit the winner, then flush the stale writer without sleeps.
        try (var first = entityManagers.createEntityManager(); var second = entityManagers.createEntityManager()) {
            first.getTransaction().begin();
            second.getTransaction().begin();
            try {
                if (updateAccount) {
                    var winner = first.find(Account.class, firstAccount.getId());
                    var stale = second.find(Account.class, firstAccount.getId());
                    // No account mutation API exists until F16/F18. Modify fixtures only.
                    ReflectionTestUtils.setField(winner, "status", AccountStatus.LOCKED);
                    ReflectionTestUtils.setField(winner, "updatedAt", NOW.plusSeconds(1));
                    ReflectionTestUtils.setField(stale, "passwordHash", "{bcrypt}stale-test-fixture");
                    ReflectionTestUtils.setField(stale, "updatedAt", NOW.plusSeconds(2));
                    ReflectionTestUtils.setField(stale, "passwordChangedAt", NOW.plusSeconds(2));
                } else {
                    first.find(Player.class, player.getId()).linkAccount(
                            first.getReference(Account.class, firstAccount.getId()), NOW.plusSeconds(1));
                    second.find(Player.class, player.getId()).linkAccount(
                            second.getReference(Account.class, secondAccount.getId()), NOW.plusSeconds(2));
                }
                first.getTransaction().commit();
                var winnerSnapshot = snapshot();
                assertThatThrownBy(second::flush).isInstanceOf(OptimisticLockException.class);
                second.getTransaction().rollback();
                assertThat(snapshot()).isEqualTo(winnerSnapshot);
            } finally {
                if (first.getTransaction().isActive()) first.getTransaction().rollback();
                if (second.getTransaction().isActive()) second.getTransaction().rollback();
            }
        }
        transaction.executeWithoutResult(status -> {
            if (updateAccount) {
                var stored = accounts.findById(firstAccount.getId()).orElseThrow();
                assertThat(stored.getRevision()).isEqualTo(1);
                assertThat(stored.getStatus()).isEqualTo(AccountStatus.LOCKED);
                assertThat(stored.getPasswordHash()).isEqualTo(HASH);
                assertThat(stored.getPasswordChangedAt()).isEqualTo(NOW);
            } else {
                var stored = players.findById(player.getId()).orElseThrow();
                assertThat(stored.getRevision()).isEqualTo(1);
                assertThat(stored.getAccount().getId()).isEqualTo(firstAccount.getId());
            }
        });
    }

    private Account account(String email) {
        return new Account(email, HASH, AccountRole.PLAYER, NOW);
    }

    private Player guest() {
        return new Player("Khách chơi", AvatarCode.AVATAR_01, NOW);
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        return Map.of("accounts", jdbc.queryForList("SELECT * FROM accounts ORDER BY id"),
                "players", jdbc.queryForList("SELECT * FROM players ORDER BY id"));
    }
}

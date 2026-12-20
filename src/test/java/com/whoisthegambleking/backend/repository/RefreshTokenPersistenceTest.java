package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class RefreshTokenPersistenceTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:refresh-persistence-" + UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-06T12:30:00.123456Z");
    private static final String ACCOUNT_HASH = "a".repeat(64);
    private static final String GUEST_HASH = "b".repeat(64);
    private final RefreshTokenRepository tokens;
    private final AuthSessionRepository families;
    private final PlayerRepository players;
    private final AccountRepository accounts;
    private final LoginIdentityRepository identities;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactions;
    private final JdbcTemplate jdbc;
    private UUID accountId;
    private UUID playerId;
    private UUID guestId;
    private UUID familyId;
    private UUID guestFamilyId;
    private UUID tokenId;

    @Autowired
    RefreshTokenPersistenceTest(RefreshTokenRepository tokens, AuthSessionRepository families,
                                PlayerRepository players, AccountRepository accounts, LoginIdentityRepository identities,
                                EntityManager entityManager, PlatformTransactionManager transactions, JdbcTemplate jdbc) {
        this.tokens = tokens;
        this.families = families;
        this.players = players;
        this.accounts = accounts;
        this.identities = identities;
        this.entityManager = entityManager;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
    }

    @BeforeEach
    void seedOnlyDisposableDatabase() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        for (String table : List.of("refresh_tokens", "auth_sessions", "players", "accounts", "categories")) {
            jdbc.update("DELETE FROM " + table);
        }
        transaction().executeWithoutResult(status -> {
            var account = accounts.saveAndFlush(new Account("refresh@example.test", "fixture-hash", AccountRole.PLAYER, NOW.minusSeconds(60)));
            var player = new Player("Account player", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
            player.linkAccount(account, NOW.minusSeconds(60));
            player = players.saveAndFlush(player);
            var guest = players.saveAndFlush(new Player("Guest player", AvatarCode.AVATAR_02, NOW.minusSeconds(60)));
            var family = families.saveAndFlush(new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(3600)));
            var guestFamily = families.saveAndFlush(new AuthSession(guest, PrincipalType.GUEST, NOW.minusSeconds(60), NOW.plusSeconds(3600)));
            accountId = account.getId();
            playerId = player.getId();
            guestId = guest.getId();
            familyId = family.getId();
            guestFamilyId = guestFamily.getId();
            tokenId = tokens.saveAndFlush(new RefreshToken(family, 0, ACCOUNT_HASH, NOW)).getId();
            tokens.saveAndFlush(new RefreshToken(guestFamily, 0, GUEST_HASH, NOW));
        });
        jdbc.update("INSERT INTO categories(code) VALUES ('REFRESH_PRESERVE')");
    }

    @Test
    void persistedHashChainReloadsWithLazyFamilyAndRetainsUsedCredential() {
        transaction().executeWithoutResult(status -> {
            var token = entityManager.find(RefreshToken.class, tokenId);
            assertThat(Hibernate.isInitialized(token.getFamily())).isFalse();
            assertThat(token.toString()).doesNotContain(ACCOUNT_HASH);
            assertThat(Hibernate.isInitialized(token.getFamily())).isFalse();
            assertThat(token.getId().version()).isEqualTo(7);
            assertThat(token.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
            assertThat(token.getCredentialHash()).isEqualTo(ACCOUNT_HASH);
            assertThat(token.getCreatedAt()).isEqualTo(NOW);
            lockOwner();
            var family = tokens.lockCurrentFamily(familyId, playerId).orElseThrow();
            token = tokens.lockCurrentToken(tokenId, familyId).orElseThrow();
            assertThat(entityManager.getLockMode(family)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
            assertThat(entityManager.getLockMode(token)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
            token.markUsed(NOW.plusSeconds(1));
            tokens.saveAndFlush(new RefreshToken(family, 1, "c".repeat(64), NOW.plusSeconds(1)));
        });
        var rows = jdbc.queryForList("SELECT * FROM refresh_tokens WHERE family_id = ? ORDER BY generation", familyId);
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().get("CREDENTIAL_HASH")).isEqualTo(ACCOUNT_HASH);
        assertThat(((OffsetDateTime) rows.getFirst().get("USED_AT")).toInstant()).isEqualTo(NOW.plusSeconds(1));
        assertThat(rows.get(1).get("GENERATION")).isEqualTo(1L);
        assertThat(rows.get(1).get("USED_AT")).isNull();
        transaction().executeWithoutResult(status -> assertThat(tokens.findIdentityByHash(ACCOUNT_HASH)).isPresent());
    }

    @Test
    void scalarDiscoveryPreservesGuestAndAccountIdentityWithoutLoadingEntities() {
        transaction().executeWithoutResult(status -> {
            var statistics = entityManager.unwrap(Session.class).getStatistics();
            assertThat(statistics.getEntityCount()).isZero();
            assertThat(tokens.findIdentityByHash(ACCOUNT_HASH)).contains(
                    new RefreshTokenRepository.Identity(tokenId, familyId, playerId, accountId));
            var guest = tokens.findIdentityByHash(GUEST_HASH).orElseThrow();
            assertThat(guest.familyId()).isEqualTo(guestFamilyId);
            assertThat(guest.playerId()).isEqualTo(guestId);
            assertThat(guest.accountId()).isNull();
            assertThat(tokens.findIdentityByHash("f".repeat(64))).isEmpty();
            assertThat(statistics.getEntityCount()).isZero();
        });
    }

    @Test
    void ownedLookupsRejectOtherPlayerAndFamilyWithoutChangingRows() {
        var before = snapshot();
        transaction().executeWithoutResult(status -> {
            lockOwner();
            assertThat(tokens.lockCurrentFamily(familyId, guestId)).isEmpty();
            assertThat(tokens.lockCurrentFamily(familyId, playerId)).isPresent();
            assertThat(tokens.lockCurrentToken(tokenId, guestFamilyId)).isEmpty();
            assertThat(tokens.lockCurrentToken(tokenId, familyId)).isPresent();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void lockingRefreshesPreManagedRevocationAndUsedState() {
        transaction().executeWithoutResult(status -> {
            var staleFamily = entityManager.find(AuthSession.class, familyId);
            var staleToken = entityManager.find(RefreshToken.class, tokenId);
            assertThat(staleFamily.getRevokedAt()).isNull();
            assertThat(staleToken.getUsedAt()).isNull();
            var independent = transaction();
            independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            independent.executeWithoutResult(other -> {
                jdbc.update("UPDATE auth_sessions SET revoked_at = ?, revision = revision + 1 WHERE id = ?", NOW.plusSeconds(1), familyId);
                jdbc.update("UPDATE refresh_tokens SET used_at = ? WHERE id = ?", NOW.plusSeconds(1), tokenId);
            });
            assertThat(staleFamily.getRevokedAt()).isNull();
            assertThat(staleToken.getUsedAt()).isNull();
            lockOwner();
            var family = tokens.lockCurrentFamily(familyId, playerId).orElseThrow();
            var token = tokens.lockCurrentToken(tokenId, familyId).orElseThrow();
            assertThat(family.getRevokedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(family.getRevision()).isEqualTo(1);
            assertThat(token.getUsedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(tokens.findIdentityByHash(ACCOUNT_HASH)).isPresent();
        });
    }

    @Test
    void dirtyCheckingUpdatesOnlyUsedTimeLeavingTokenMetadataImmutable() {
        var before = jdbc.queryForMap("SELECT * FROM refresh_tokens WHERE id = ?", tokenId);
        transaction().executeWithoutResult(status -> {
            lockOwner();
            tokens.lockCurrentFamily(familyId, playerId).orElseThrow();
            var token = tokens.lockCurrentToken(tokenId, familyId).orElseThrow();
            ReflectionTestUtils.setField(token, "family", entityManager.getReference(AuthSession.class, guestFamilyId));
            ReflectionTestUtils.setField(token, "generation", 99L);
            ReflectionTestUtils.setField(token, "credentialHash", "d".repeat(64));
            ReflectionTestUtils.setField(token, "createdAt", NOW.minusSeconds(1));
            token.markUsed(NOW.plusSeconds(1));
        });
        var after = jdbc.queryForMap("SELECT * FROM refresh_tokens WHERE id = ?", tokenId);
        assertThat(((OffsetDateTime) after.remove("USED_AT")).toInstant()).isEqualTo(NOW.plusSeconds(1));
        before.remove("USED_AT");
        assertThat(after).isEqualTo(before);
    }

    @Test
    void rollbackRestoresConsumedTokenAndRemovesAlreadyFlushedSuccessor() {
        var before = snapshot();
        transaction().executeWithoutResult(status -> {
            lockOwner();
            var family = tokens.lockCurrentFamily(familyId, playerId).orElseThrow();
            var token = tokens.lockCurrentToken(tokenId, familyId).orElseThrow();
            token.markUsed(NOW.plusSeconds(1));
            tokens.saveAndFlush(new RefreshToken(family, 1, "c".repeat(64), NOW.plusSeconds(1)));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class)).isEqualTo(3);
            status.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    private void lockOwner() {
        identities.lockCurrentPlayer(playerId).orElseThrow();
        identities.lockCurrentAccount(accountId).orElseThrow();
    }

    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(transactions);
        transaction.setTimeout(15);
        return transaction;
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("accounts", "players", "auth_sessions", "refresh_tokens", "categories",
                "subcategories", "questions", "question_versions", "admin_audit_logs")) {
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }
}

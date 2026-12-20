package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AccountRepository;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class GuestUpgradePersistenceTest extends RegistrationPersistenceSupport {
    @Autowired
    GuestUpgradePersistenceTest(AccountRegistrationService registration, GuestUpgradeService upgrades,
                                PlayerRepository players, AccountRepository accounts, JdbcTemplate jdbc,
                                PlatformTransactionManager transactions, GatedEncoder encoder) {
        super(registration, upgrades, players, accounts, jdbc, transactions, encoder);
    }

    @Test
    void commitsUpgradeWithStableProfileAndExactlyOneRevisionIncrement() {
        // Preserve a previous edit and nonzero revision, not just a fresh guest.
        jdbc.update("UPDATE players SET nickname = 'Đã cập nhật', avatar_code = 'AVATAR_07', revision = 4, updated_at = ? WHERE id = ?",
                NOW.minusSeconds(1), guestId);
        var before = snapshot();
        var response = upgrades.upgrade(guestId, " UPGRADE@EXAMPLE.TEST ", PASSWORD);
        assertIsolated();
        assertThat(response.playerId()).isEqualTo(guestId);
        assertThat(response.createdAt()).isEqualTo(EARLIER);
        assertThat(response.updatedAt()).isEqualTo(NOW);
        assertThat(response.nickname()).isEqualTo("Đã cập nhật");
        assertThat(response.avatarCode()).isEqualTo(AvatarCode.AVATAR_07);
        assertThat(playerRow(guestId).get("REVISION")).isEqualTo(5L);
        assertStoredProfile(response);
        assertStoredAccount(accountId(guestId), "upgrade@example.test");
        transaction.executeWithoutResult(status -> {
            var reloaded = players.findByAccountId(accountId(guestId)).orElseThrow();
            assertThat(reloaded.getId()).isEqualTo(guestId);
            assertThat(reloaded.getCreatedAt()).isEqualTo(EARLIER);
            assertThat(reloaded.getRevision()).isEqualTo(5L);
        });
        assertPreservedExcept(before, Set.of(accountId(guestId)), Set.of(), Set.of(guestId));
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void everyPersistedAvatarSurvivesUpgrade(AvatarCode avatar) {
        jdbc.update("UPDATE players SET avatar_code = ? WHERE id = ?", avatar.name(), guestId);
        var before = snapshot();
        var response = upgrades.upgrade(guestId, "avatar@example.test", PASSWORD);
        assertThat(response.avatarCode()).isEqualTo(avatar);
        assertStoredProfile(response);
        assertThat(playerRow(guestId).get("REVISION")).isEqualTo(1L);
        assertPreservedExcept(before, Set.of(accountId(guestId)), Set.of(), Set.of(guestId));
    }

    @Test
    void legacyUuidV4PlayerIsNotReplacedDuringUpgrade() {
        UUID legacy = UUID.fromString("33c3f0f0-c1e0-4b54-98ab-d96f59890898");
        jdbc.update("UPDATE players SET id = ? WHERE id = ?", legacy, guestId);
        guestId = legacy;
        var before = snapshot();
        var response = upgrades.upgrade(legacy, "legacy@example.test", PASSWORD);
        assertThat(response.playerId()).isEqualTo(legacy);
        assertThat(response.playerId().version()).isEqualTo(4);
        assertThat(accountId(legacy).version()).isEqualTo(7);
        assertPreservedExcept(before, Set.of(accountId(legacy)), Set.of(), Set.of(legacy));
    }

    @Test
    void equalClockTimeWorksButFutureProfileTimeRejectsWithoutWrites() {
        jdbc.update("UPDATE players SET updated_at = ? WHERE id = ?", NOW.plusNanos(1000), guestId);
        var before = snapshot();
        assertThatThrownBy(() -> upgrades.upgrade(guestId, "backward@example.test", PASSWORD))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
        jdbc.update("UPDATE players SET updated_at = ? WHERE id = ?", NOW, guestId);
        before = snapshot();
        var response = upgrades.upgrade(guestId, "equal@example.test", PASSWORD);
        assertThat(response.updatedAt()).isEqualTo(NOW);
        assertThat(response.createdAt()).isEqualTo(EARLIER);
        assertThat(playerRow(guestId).get("REVISION")).isEqualTo(1L);
        assertPreservedExcept(before, Set.of(accountId(guestId)), Set.of(), Set.of(guestId));
    }

    @Test
    void rejectedIdentityMissingPlayerValidationAndDuplicatePreserveEveryRow() {
        var before = snapshot();
        assertError(catchThrowable(() -> upgrades.upgrade(null, null, null)), ErrorCode.UNAUTHENTICATED);
        assertError(catchThrowable(() -> upgrades.upgrade(UUID.fromString("00000000-0000-0000-0000-000000000001"),
                "missing@example.test", PASSWORD)), ErrorCode.PLAYER_NOT_FOUND);
        assertError(catchThrowable(() -> upgrades.upgrade(guestId, "invalid", PASSWORD)), ErrorCode.VALIDATION_ERROR);
        assertError(catchThrowable(() -> upgrades.upgrade(guestId, " EXISTING@EXAMPLE.TEST ", PASSWORD)),
                ErrorCode.REGISTRATION_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void linkedAndRepeatedUpgradeCannotReassignAnAccount() {
        var response = upgrades.upgrade(guestId, "first@example.test", PASSWORD);
        var before = snapshot();
        assertError(catchThrowable(() -> upgrades.upgrade(guestId, "second@example.test", PASSWORD)),
                ErrorCode.PLAYER_ALREADY_REGISTERED);
        UUID existingPlayer = jdbc.queryForObject("SELECT id FROM players WHERE nickname = 'Existing account'", UUID.class);
        assertError(catchThrowable(() -> upgrades.upgrade(existingPlayer, "other@example.test", PASSWORD)),
                ErrorCode.PLAYER_ALREADY_REGISTERED);
        assertStoredProfile(response);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void failedPlayerLinkAtCommitRollsBackNewAccountAndKeepsGuest() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE players ADD CONSTRAINT test_reject_link CHECK (account_id IS NULL OR nickname <> 'Existing guest')");
        try {
            assertThatThrownBy(() -> upgrades.upgrade(guestId, "reject@example.test", PASSWORD))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE players DROP CONSTRAINT test_reject_link");
        }
    }

    @Test
    void callerRollbackAfterFlushedLinkAndAccountRestoresOriginalRows() {
        var before = snapshot();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            upgrades.upgrade(guestId, "rollback@example.test", PASSWORD);
            players.flush();
            assertThat(accountId(guestId)).isNotNull();
            assertThat(playerRow(guestId).get("REVISION")).isEqualTo(1L);
            throw new IllegalStateException("Deliberate caller failure after link flush");
        })).isInstanceOf(IllegalStateException.class).hasMessageStartingWith("Deliberate caller failure");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void unrelatedAccountCheckFailureLeavesGuestUntouched() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE accounts ADD CONSTRAINT test_reject_upgrade_account CHECK (email <> 'reject@example.test')");
        try {
            assertThatThrownBy(() -> upgrades.upgrade(guestId, "reject@example.test", PASSWORD))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE accounts DROP CONSTRAINT test_reject_upgrade_account");
        }
    }

    @Test
    void twoGuestsCompetingForOneEmailLeaveLoserGuestUnchanged() throws Exception {
        UUID second = players.saveAndFlush(new Player("Second guest", AvatarCode.AVATAR_03, EARLIER)).getId();
        var before = snapshot();
        var outcomes = race(() -> upgrades.upgrade(guestId, " RACE@EXAMPLE.TEST ", PASSWORD),
                () -> upgrades.upgrade(second, "race@example.test", PASSWORD));
        var winners = outcomes.stream().filter(PlayerProfileResponse.class::isInstance)
                .map(PlayerProfileResponse.class::cast).toList();
        assertThat(winners).hasSize(1);
        assertThat(outcomes.stream().filter(AppException.class::isInstance).toList()).singleElement()
                .satisfies(error -> assertError((Throwable) error, ErrorCode.REGISTRATION_CONFLICT));
        UUID winner = winners.getFirst().playerId();
        UUID loser = winner.equals(guestId) ? second : guestId;
        assertStoredAccount(accountId(winner), "race@example.test");
        assertThat(playerRow(loser).get("ACCOUNT_ID")).isNull();
        assertThat(playerRow(loser).get("REVISION")).isEqualTo(0L);
        assertPreservedExcept(before, Set.of(accountId(winner)), Set.of(), Set.of(winner));
    }

    @Test
    void overlappingUpgradesOfSamePlayerBlockThenRejectSecondWithoutOrphanAccount() throws Exception {
        var before = snapshot();
        var firstLinked = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> transaction.execute(status -> {
                var response = upgrades.upgrade(guestId, "winner@example.test", PASSWORD);
                players.flush();
                firstLinked.countDown();
                awaitLatch(releaseFirst);
                return response;
            }));
            awaitLatch(firstLinked);
            var second = executor.submit(() -> outcome(() -> upgrades.upgrade(guestId, "loser@example.test", PASSWORD)));
            awaitBlockedConnection();
            releaseFirst.countDown();
            var winner = first.get(15, TimeUnit.SECONDS);
            assertError((Throwable) second.get(15, TimeUnit.SECONDS), ErrorCode.PLAYER_ALREADY_REGISTERED);
            assertStoredProfile(winner);
            assertStoredAccount(accountId(guestId), "winner@example.test");
            assertThat(playerRow(guestId).get("REVISION")).isEqualTo(1L);
            assertPreservedExcept(before, Set.of(accountId(guestId)), Set.of(), Set.of(guestId));
        } finally {
            releaseFirst.countDown();
            stop(executor);
        }
    }

    @Test
    void failedLockWaitDoesNotWriteAndGuestCanUpgradeAfterLockIsReleased() throws Exception {
        var before = snapshot();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var holder = executor.submit(() -> transaction.executeWithoutResult(status -> {
                players.findLockedById(guestId).orElseThrow();
                locked.countDown();
                awaitLatch(release);
            }));
            awaitLatch(locked);
            // The real query's lock hint and test datasource lock timeout bound this wait.
            Throwable failure = catchThrowable(() -> upgrades.upgrade(guestId, "waiter@example.test", PASSWORD));
            assertThat(failure).isInstanceOf(org.springframework.dao.PessimisticLockingFailureException.class);
            assertThat(snapshot()).isEqualTo(before);
            release.countDown();
            holder.get(15, TimeUnit.SECONDS);
            var response = upgrades.upgrade(guestId, "after-lock@example.test", PASSWORD);
            assertStoredProfile(response);
            assertPreservedExcept(before, Set.of(accountId(guestId)), Set.of(), Set.of(guestId));
        } finally {
            release.countDown();
            stop(executor);
        }
    }
}

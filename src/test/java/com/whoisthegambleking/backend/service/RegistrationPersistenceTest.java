package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.enums.AccountRole;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class RegistrationPersistenceTest extends RegistrationPersistenceSupport {
    @Autowired
    RegistrationPersistenceTest(AccountRegistrationService registration, GuestUpgradeService upgrades,
                                PlayerRepository players, AccountRepository accounts, JdbcTemplate jdbc,
                                PlatformTransactionManager transactions, GatedEncoder encoder) {
        super(registration, upgrades, players, accounts, jdbc, transactions, encoder);
    }

    @Test
    void commitsCanonicalAccountAndProfileWithRealPasswordHash() {
        var before = snapshot();
        var response = registration.register("  NEW@Example.Test  ", PASSWORD, "  Tiến\u00a0  cờ  ", null);
        assertIsolated();
        assertStoredProfile(response);
        assertStoredAccount(accountId(response.playerId()), "new@example.test");
        assertThat(response.nickname()).isEqualTo("Tiến cờ");
        assertThat(response.avatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        assertThat(response.createdAt()).isEqualTo(NOW);
        assertThat(response.updatedAt()).isEqualTo(NOW);
        assertThat(response.playerId().version()).isEqualTo(7);
        assertThat(response.playerId().variant()).isEqualTo(2);
        assertThat(response.playerId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(playerRow(response.playerId()).get("REVISION")).isEqualTo(0L);
        transaction.executeWithoutResult(status -> {
            var stored = players.findById(response.playerId()).orElseThrow();
            assertThat(stored.getAccount().getEmail()).isEqualTo("new@example.test");
            assertThat(stored.getId()).isEqualTo(response.playerId());
        });
        assertPreservedExcept(before, Set.of(accountId(response.playerId())), Set.of(response.playerId()), Set.of());
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void commitsEveryApprovedAvatar(AvatarCode avatar) {
        var before = snapshot();
        var response = registration.register("avatar@example.test", PASSWORD, "Người chơi", avatar);
        assertStoredProfile(response);
        assertThat(response.avatarCode()).isEqualTo(avatar);
        assertPreservedExcept(before, Set.of(accountId(response.playerId())), Set.of(response.playerId()), Set.of());
    }

    @Test
    void supportsMaximumEmailAndNormalizedVietnameseProfileStorageBounds() {
        var before = snapshot();
        String email = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
        var response = registration.register(email, PASSWORD,
                java.text.Normalizer.normalize("ế".repeat(40), java.text.Normalizer.Form.NFD), null);
        assertThat(response.nickname()).isEqualTo("ế".repeat(40));
        assertStoredAccount(accountId(response.playerId()), email);
        assertStoredProfile(response);
        assertPreservedExcept(before, Set.of(accountId(response.playerId())), Set.of(response.playerId()), Set.of());
    }

    @Test
    void knownDuplicateAndInvalidInputLeaveEveryTableUnchanged() {
        var before = snapshot();
        assertError(catchThrowable(() -> registration.register(" EXISTING@EXAMPLE.TEST ", PASSWORD,
                "Người chơi", null)), ErrorCode.REGISTRATION_CONFLICT);
        assertError(catchThrowable(() -> registration.register("invalid", PASSWORD, "Người chơi", null)),
                ErrorCode.VALIDATION_ERROR);
        assertError(catchThrowable(() -> registration.register("new@example.test", "short", "Người chơi", null)),
                ErrorCode.VALIDATION_ERROR);
        assertError(catchThrowable(() -> registration.register("new@example.test", PASSWORD, "A", null)),
                ErrorCode.VALIDATION_ERROR);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void actualHibernateEmailConstraintMetadataIsRecognizedAndNotAnotherCheck() {
        var before = snapshot();
        Throwable error = catchThrowable(() -> accounts.saveAndFlush(new Account("existing@example.test",
                "fixture-encoded-hash", AccountRole.PLAYER, NOW)));
        assertThat(error).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(AccountConstraintErrors.isEmailConflict((DataIntegrityViolationException) error)).isTrue();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void failedPlayerCommitRollsBackAlreadyFlushedAccount() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE players ADD CONSTRAINT test_reject_registration CHECK (nickname <> 'Reject registration')");
        try {
            assertThatThrownBy(() -> registration.register("reject@example.test", PASSWORD, "Reject registration", null))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE players DROP CONSTRAINT test_reject_registration");
        }
    }

    @Test
    void accountCheckFailureIsNotMisclassifiedAsDuplicateAndWritesNothing() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE accounts ADD CONSTRAINT test_reject_account CHECK (email <> 'reject@example.test')");
        try {
            assertThatThrownBy(() -> registration.register("reject@example.test", PASSWORD, "Player", null))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE accounts DROP CONSTRAINT test_reject_account");
        }
    }

    @Test
    void callerFailureAfterBothWritesFlushRestoresAllRows() {
        var before = snapshot();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var response = registration.register("rollback@example.test", PASSWORD, "Player", null);
            players.flush();
            assertThat(accountId(response.playerId())).isNotNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE email = 'rollback@example.test'",
                    Integer.class)).isEqualTo(1);
            throw new IllegalStateException("Deliberate caller failure after account/player flush");
        })).isInstanceOf(IllegalStateException.class).hasMessageStartingWith("Deliberate caller failure");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void realTransactionalServiceRejectsEncoderFailureWithoutPartialData() {
        var before = snapshot();
        encoder.beforeEncode = () -> { throw new IllegalStateException("Deliberate encoding failure"); };
        try {
            assertThatThrownBy(() -> registration.register("encode@example.test", PASSWORD, "Player", null))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Deliberate encoding failure");
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            encoder.beforeEncode = () -> {};
        }
    }

    @Test
    void simultaneousCanonicalEmailRegistrationsHaveOneWinnerAndNoOrphans() throws Exception {
        var before = snapshot();
        var outcomes = race(() -> registration.register(" RACE@EXAMPLE.TEST ", PASSWORD, "First player", null),
                () -> registration.register("race@example.test", PASSWORD, "Second player", null));
        var winners = outcomes.stream().filter(PlayerProfileResponse.class::isInstance)
                .map(PlayerProfileResponse.class::cast).toList();
        assertThat(winners).hasSize(1);
        assertThat(outcomes.stream().filter(AppException.class::isInstance).toList()).singleElement()
                .satisfies(error -> assertError((Throwable) error, ErrorCode.REGISTRATION_CONFLICT));
        var winner = winners.getFirst();
        assertStoredProfile(winner);
        assertStoredAccount(accountId(winner.playerId()), "race@example.test");
        assertPreservedExcept(before, Set.of(accountId(winner.playerId())), Set.of(winner.playerId()), Set.of());
    }

    @Test
    void registrationAndUpgradeShareTheSameUniqueEmailArbitration() throws Exception {
        var before = snapshot();
        var outcomes = race(() -> registration.register("mixed@example.test", PASSWORD, "New player", null),
                () -> upgrades.upgrade(guestId, " MIXED@EXAMPLE.TEST ", PASSWORD));
        var winners = outcomes.stream().filter(PlayerProfileResponse.class::isInstance)
                .map(PlayerProfileResponse.class::cast).toList();
        assertThat(winners).hasSize(1);
        assertThat(outcomes.stream().filter(AppException.class::isInstance).toList()).singleElement()
                .satisfies(error -> assertError((Throwable) error, ErrorCode.REGISTRATION_CONFLICT));
        var winner = winners.getFirst();
        assertStoredAccount(accountId(winner.playerId()), "mixed@example.test");
        boolean guestWon = winner.playerId().equals(guestId);
        assertPreservedExcept(before, Set.of(accountId(winner.playerId())),
                guestWon ? Set.of() : Set.of(winner.playerId()), guestWon ? Set.of(guestId) : Set.of());
        if (!guestWon) assertThat(playerRow(guestId).get("ACCOUNT_ID")).isNull();
    }
}

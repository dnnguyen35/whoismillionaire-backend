package com.whoisthegambleking.backend.service;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GuestPlayerPersistenceTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:guest-player-persistence-" + UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00.123456Z");
    private static final List<String> TABLES = List.of("accounts", "players", "categories",
            "subcategories", "questions", "question_versions", "admin_audit_logs");
    private final GuestPlayerService service;
    private final PlayerProfileService profiles;
    private final PlayerRepository players;
    private final AccountRepository accounts;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    @Autowired
    GuestPlayerPersistenceTest(GuestPlayerService service, PlayerProfileService profiles,
                               PlayerRepository players, AccountRepository accounts,
                               JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.service = service;
        this.profiles = profiles;
        this.players = players;
        this.accounts = accounts;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration {
        @Bean
        @Primary
        Clock guestTestClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
    }

    @BeforeAll
    void startupDoesNotCreateAccountsOrGuests() {
        assertIsolatedAndNonTransactional();
        assertThat(accounts.count()).isZero();
        assertThat(players.count()).isZero();
        assertThat(AopUtils.isAopProxy(service)).isTrue();
    }

    @BeforeEach
    void seedOnlyThisDisposableDatabase() {
        assertIsolatedAndNonTransactional();
        jdbc.update("DELETE FROM players");
        jdbc.update("DELETE FROM accounts");
        jdbc.update("DELETE FROM categories");
        var earlier = NOW.minusSeconds(60);
        var account = accounts.saveAndFlush(new Account("existing@example.test", "{bcrypt}test-fixture", AccountRole.PLAYER, earlier));
        var linked = new Player("Existing player", AvatarCode.AVATAR_02, earlier);
        linked.linkAccount(account, earlier);
        players.saveAllAndFlush(List.of(linked, new Player("Existing guest", AvatarCode.AVATAR_03, earlier)));
        jdbc.update("INSERT INTO categories(code) VALUES ('EXISTING_CATEGORY')");
    }

    @Test
    void commitsOneGuestWithDefaultAvatarAndLeavesExistingRowsUntouched() {
        var before = snapshot();
        var response = service.create("  Khách\u00a0  mới  ", null);

        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertStoredGuest(response, "Khách mới", AvatarCode.AVATAR_01);
        assertOnlyGuestsAdded(before, List.of(response.playerId()));
        assertThat(profiles.get(response.playerId())).isEqualTo(response);
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void persistsEveryExplicitAvatar(AvatarCode avatar) {
        var before = snapshot();
        var response = service.create("Khách chọn ảnh", avatar);
        assertStoredGuest(response, "Khách chọn ảnh", avatar);
        assertOnlyGuestsAdded(before, List.of(response.playerId()));
    }

    @ParameterizedTest
    @MethodSource("normalizedNicknames")
    void persistsNormalizedUnicodeAndStorageBoundaries(String raw, String expected) {
        var before = snapshot();
        var response = service.create(raw, null);
        assertStoredGuest(response, expected, AvatarCode.AVATAR_01);
        assertOnlyGuestsAdded(before, List.of(response.playerId()));
    }

    static Stream<Arguments> normalizedNicknames() {
        return Stream.of(
                Arguments.of(Normalizer.normalize("Tiến cờ", Normalizer.Form.NFD), "Tiến cờ"),
                Arguments.of(Normalizer.normalize("ế".repeat(40), Normalizer.Form.NFD), "ế".repeat(40)),
                Arguments.of("😀".repeat(20), "😀".repeat(20)));
    }

    @Test
    void repeatedNicknameCreatesIndependentGuestIdentitiesWithoutAccounts() {
        var before = snapshot();
        var first = service.create("Same nickname", null);
        var second = service.create("Same nickname", null);

        assertThat(first.playerId()).isNotEqualTo(second.playerId());
        assertStoredGuest(first, "Same nickname", AvatarCode.AVATAR_01);
        assertStoredGuest(second, "Same nickname", AvatarCode.AVATAR_01);
        assertOnlyGuestsAdded(before, List.of(first.playerId(), second.playerId()));
    }

    @ParameterizedTest
    @MethodSource("invalidNicknames")
    void invalidInputPreservesAllExistingRows(String raw) {
        var before = snapshot();
        assertThatThrownBy(() -> service.create(raw, null)).isInstanceOf(AppException.class)
                .satisfies(error -> assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR));
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidNicknames() {
        return Stream.of(null, " ", "😀", "A\nB", "Đ".repeat(41))
                .map(value -> Arguments.of((Object) value));
    }

    @Test
    void callerTransactionFailureRollsBackGuestEvenAfterInsertWasFlushed() {
        var before = snapshot();
        var createdId = new AtomicReference<UUID>();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var response = service.create("Rolled back guest", null);
            createdId.set(response.playerId());
            players.flush();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM players WHERE id = ?", Integer.class, createdId.get())).isEqualTo(1);
            throw new IllegalStateException("Deliberate failure after flushed guest insert");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Deliberate failure after flushed guest insert");

        assertThat(createdId.get()).isNotNull();
        assertThat(players.findById(createdId.get())).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void ownTransactionCommitFailureReturnsNoProfileAndPreservesExistingRows() {
        var before = snapshot();
        // Only this guarded disposable DB receives a temporary fault-injection check.
        jdbc.execute("ALTER TABLE players ADD CONSTRAINT test_reject_guest CHECK (nickname <> 'Reject guest')");
        try {
            assertThatThrownBy(() -> service.create("Reject guest", null)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE players DROP CONSTRAINT test_reject_guest");
        }
    }

    private void assertStoredGuest(PlayerProfileResponse response, String nickname, AvatarCode avatar) {
        var row = jdbc.queryForMap("SELECT * FROM players WHERE id = ?", response.playerId());
        assertThat(row.get("ID")).isEqualTo(response.playerId());
        assertThat(response.playerId().version()).isEqualTo(7);
        assertThat(response.playerId().variant()).isEqualTo(2);
        assertThat(response.playerId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(row.get("NICKNAME")).isEqualTo(nickname);
        assertThat(row.get("AVATAR_CODE")).isEqualTo(avatar.name());
        assertThat(row.get("ACCOUNT_ID")).isNull();
        assertThat(row.get("REVISION")).isEqualTo(0L);
        assertThat(((OffsetDateTime) row.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
        assertThat(((OffsetDateTime) row.get("UPDATED_AT")).toInstant()).isEqualTo(NOW);
        assertThat(response.nickname()).isEqualTo(nickname);
        assertThat(response.avatarCode()).isEqualTo(avatar);
        assertThat(response.createdAt()).isEqualTo(NOW);
        assertThat(response.updatedAt()).isEqualTo(NOW);
    }

    private void assertOnlyGuestsAdded(Map<String, List<Map<String, Object>>> before, List<UUID> addedIds) {
        var after = snapshot();
        assertThat(after.get("players")).hasSize(before.get("players").size() + addedIds.size());
        assertThat(after.get("players").stream().filter(row -> !addedIds.contains(row.get("ID"))).toList())
                .containsExactlyElementsOf(before.get("players"));
        for (String table : TABLES) {
            if (!table.equals("players")) assertThat(after.get(table)).as("unchanged %s", table).isEqualTo(before.get(table));
        }
    }

    private void assertIsolatedAndNonTransactional() {
        assertThat(jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        return result;
    }
}

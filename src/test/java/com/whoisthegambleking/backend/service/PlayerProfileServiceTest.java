package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.PlayerProfileUpdateRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlayerProfileServiceTest {
    private static final Instant CREATED = Instant.parse("2026-12-05T10:00:00Z");
    private static final Instant NOW = CREATED.plusSeconds(60);
    @Mock private PlayerRepository players;
    private PlayerProfileService service;
    private final PlayerMapper mapper = Mappers.getMapper(PlayerMapper.class);
    private final PlayerProfileValidator validator = new PlayerProfileValidator();

    @BeforeEach
    void setUp() {
        service = new PlayerProfileService(players, mapper, validator, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsOnlyAuthenticatedPlayerWithoutMutatingState(boolean linked) {
        var player = player(linked);
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var before = mapper.toResponse(player);

        assertThat(service.get(player.getId())).isEqualTo(before);
        assertThat(mapper.toResponse(player)).isEqualTo(before);
        assertThat(player.getRevision()).isEqualTo(7);
        verify(players).findById(player.getId());
        verifyNoMoreInteractions(players);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updatesEditableFieldsUsingClockAndPreservesIdentityAccountCreationAndRevision(boolean linked) {
        var player = player(linked);
        var id = player.getId();
        var account = player.getAccount();
        when(players.findById(id)).thenReturn(Optional.of(player));

        var response = service.update(id, new PlayerProfileUpdateRequest("  Người\u00a0  chơi mới  ", AvatarCode.AVATAR_12));

        assertThat(response.playerId()).isEqualTo(id);
        assertThat(response.nickname()).isEqualTo("Người chơi mới");
        assertThat(response.avatarCode()).isEqualTo(AvatarCode.AVATAR_12);
        assertThat(response.createdAt()).isEqualTo(CREATED);
        assertThat(response.updatedAt()).isEqualTo(NOW);
        assertThat(player.getAccount()).isSameAs(account);
        assertThat(player.getRevision()).isEqualTo(7); // JPA increments only on flush.
        assertThat(mapper.toResponse(player)).isEqualTo(response);
        verify(players).findById(id);
        verifyNoMoreInteractions(players); // No insert, detached save or account query.
    }

    @Test
    void equivalentNormalizedUpdatePreservesTimestampRevisionAndProfile() {
        var player = player(true);
        var before = mapper.toResponse(player);
        var account = player.getAccount();
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var raw = "  " + Normalizer.normalize(player.getNickname(), Normalizer.Form.NFD) + "\u00a0";

        assertThat(service.update(player.getId(), new PlayerProfileUpdateRequest(raw, player.getAvatarCode())))
                .isEqualTo(before);
        assertThat(player.getUpdatedAt()).isEqualTo(CREATED);
        assertThat(player.getRevision()).isEqualTo(7);
        assertThat(player.getAccount()).isSameAs(account);
    }

    @ParameterizedTest
    @CsvSource({"Tên mới,AVATAR_01", "Tiến cờ,AVATAR_02"})
    void changingOnlyOneEditableFieldStillUpdatesTimestamp(String nickname, AvatarCode avatar) {
        var player = player(false);
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var result = service.update(player.getId(), new PlayerProfileUpdateRequest(nickname, avatar));
        assertThat(result.nickname()).isEqualTo(nickname);
        assertThat(result.avatarCode()).isEqualTo(avatar);
        assertThat(result.updatedAt()).isEqualTo(NOW);
    }

    @ParameterizedTest
    @MethodSource("validNicknames")
    void appliesSharedNicknameNormalizationAndStorageBoundaries(String raw, String expected) {
        var player = player(false);
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var response = service.update(player.getId(), new PlayerProfileUpdateRequest(raw, AvatarCode.AVATAR_01));
        assertThat(response.nickname()).isEqualTo(expected);
        assertThat(player.getNickname()).isEqualTo(expected);
    }

    static Stream<Arguments> validNicknames() {
        return Stream.of(
                Arguments.of("  Tiến   cờ  ", "Tiến cờ"),
                Arguments.of(Normalizer.normalize("Tiến cờ", Normalizer.Form.NFD), "Tiến cờ"),
                Arguments.of("\u00a0Tiến\u2003\u202f cờ\u3000", "Tiến cờ"),
                Arguments.of("AB", "AB"),
                Arguments.of("A😀", "A😀"),
                Arguments.of("😀😀", "😀😀"),
                Arguments.of("Đ".repeat(40), "Đ".repeat(40)),
                Arguments.of("😀".repeat(20), "😀".repeat(20)),
                Arguments.of(" ".repeat(127) + "AB" + " ".repeat(127), "AB"));
    }

    @ParameterizedTest
    @MethodSource("invalidNicknames")
    void invalidNicknameFailsWithSafeFieldDetailBeforeRepositoryAccess(String raw) {
        var player = player(true);
        var before = mapper.toResponse(player);
        assertValidation(() -> service.update(player.getId(), new PlayerProfileUpdateRequest(raw, AvatarCode.AVATAR_01)), "nickname");
        assertThat(mapper.toResponse(player)).isEqualTo(before);
        verifyNoInteractions(players);
    }

    static Stream<Arguments> invalidNicknames() {
        return Stream.of(null, "", " ", "\u00a0\u2003", "A", "😀",
                "Đ".repeat(41), "😀".repeat(21), " ".repeat(255) + "AB",
                "A\tB", "A\nB", "A\rB", "A\u0000B", "A\u0085B", "A\u200dB",
                "A\u202eB", "A\u2028B", "A\u2029B", "\ud800AB", "AB\udc00", "A\ud800B")
                .map(value -> Arguments.of((Object) value));
    }

    @Test
    void missingAvatarFailsBeforeLookupAndLeavesStateUnchanged() {
        var player = player(false);
        var before = mapper.toResponse(player);
        assertValidation(() -> service.update(player.getId(), new PlayerProfileUpdateRequest("Valid name", null)), "avatarCode");
        assertThat(mapper.toResponse(player)).isEqualTo(before);
        verifyNoInteractions(players);
    }

    @Test
    void nullRequestIsMalformedAndNullIdentityIsUnauthenticatedBeforeLookup() {
        assertError(() -> service.update(UUID.randomUUID(), null), ErrorCode.INVALID_REQUEST);
        assertError(() -> service.get(null), ErrorCode.UNAUTHENTICATED);
        assertError(() -> service.update(null, null), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(players);
    }

    @Test
    void missingProfileProducesStable404ForReadAndUpdate() {
        var missingId = UUID.randomUUID();
        assertError(() -> service.get(missingId), ErrorCode.PLAYER_NOT_FOUND);
        assertError(() -> service.update(missingId, new PlayerProfileUpdateRequest("Valid name", AvatarCode.AVATAR_01)),
                ErrorCode.PLAYER_NOT_FOUND);
    }

    @Test
    void repositoryFailurePropagatesWithoutPretendingAnUpdateSucceeded() {
        var id = UUID.randomUUID();
        var failure = new IllegalStateException("Repository test failure");
        when(players.findById(id)).thenThrow(failure);
        assertThatThrownBy(() -> service.update(id, new PlayerProfileUpdateRequest("Valid name", AvatarCode.AVATAR_01)))
                .isSameAs(failure);
        verify(players).findById(id);
        verifyNoMoreInteractions(players);
    }

    @Test
    void backwardClockRejectsMutationBeforeChangingAnyField() {
        var player = player(true);
        var before = mapper.toResponse(player);
        var account = player.getAccount();
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var earlier = new PlayerProfileService(players, mapper, validator, Clock.fixed(CREATED.minusSeconds(1), ZoneOffset.UTC));
        assertThatThrownBy(() -> earlier.update(player.getId(), new PlayerProfileUpdateRequest("New name", AvatarCode.AVATAR_12)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(mapper.toResponse(player)).isEqualTo(before);
        assertThat(player.getAccount()).isSameAs(account);
        assertThat(player.getRevision()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void currentPrincipalReadsUpdatesAndListsAvatarsForItsOwnedProfile(boolean linked) {
        var player = player(linked);
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var principal = principal(player, linked ? PrincipalType.ACCOUNT : PrincipalType.GUEST,
                linked ? player.getAccount().getId() : null);

        assertThat(service.getCurrent(principal).playerId()).isEqualTo(player.getId());
        assertThat(service.avatarOptions(principal)).containsExactly(AvatarCode.values());
        var updated = service.updateCurrent(principal,
                new PlayerProfileUpdateRequest("  Tên mới  ", AvatarCode.AVATAR_12));
        assertThat(updated.nickname()).isEqualTo("Tên mới");
        assertThat(updated.updatedAt()).isEqualTo(NOW);
        assertThat(updated.playerId()).isEqualTo(player.getId());
        assertThat(player.getNickname()).isEqualTo("Tên mới");
    }

    @Test
    void currentEndpointsRequireIdentityBeforeLookup() {
        assertError(() -> service.getCurrent(null), ErrorCode.UNAUTHENTICATED);
        assertError(() -> service.updateCurrent(null, null), ErrorCode.UNAUTHENTICATED);
        assertError(() -> service.avatarOptions(null), ErrorCode.UNAUTHENTICATED);
        assertError(() -> service.getCurrent(new PlayerPrincipal(null, PrincipalType.GUEST, null,
                UUID.randomUUID(), AccountRole.PLAYER)), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(players);
    }

    @ParameterizedTest
    @ValueSource(strings = {"upgraded-guest", "guest-account-claim", "foreign-account", "account-on-guest", "missing-type"})
    void currentAuthorizationRejectsMismatchedTypeOrAccountBeforeMutation(String scenario) {
        var player = player(!scenario.equals("account-on-guest"));
        when(players.findById(player.getId())).thenReturn(Optional.of(player));
        var before = mapper.toResponse(player);
        var kind = scenario.startsWith("guest") || scenario.equals("upgraded-guest")
                ? PrincipalType.GUEST : scenario.equals("missing-type") ? null : PrincipalType.ACCOUNT;
        UUID accountId = scenario.equals("upgraded-guest") ? null : UUID.randomUUID();
        var principal = principal(player, kind, accountId);

        assertError(() -> service.getCurrent(principal), ErrorCode.FORBIDDEN);
        assertError(() -> service.avatarOptions(principal), ErrorCode.FORBIDDEN);
        assertError(() -> service.updateCurrent(principal,
                new PlayerProfileUpdateRequest("New name", AvatarCode.AVATAR_12)), ErrorCode.FORBIDDEN);
        assertThat(mapper.toResponse(player)).isEqualTo(before);
    }

    private PlayerPrincipal principal(Player player, PrincipalType type, UUID accountId) {
        return new PlayerPrincipal(player.getId(), type, accountId, UUID.randomUUID(), AccountRole.PLAYER);
    }

    private Player player(boolean linked) {
        var player = new Player("Tiến cờ", AvatarCode.AVATAR_01, CREATED);
        if (linked) player.linkAccount(new Account("player@example.test", "{bcrypt}test-fixture", AccountRole.PLAYER, CREATED), CREATED);
        ReflectionTestUtils.setField(player, "revision", 7L);
        return player;
    }

    private void assertValidation(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, String field) {
        assertThatThrownBy(operation).isInstanceOf(AppException.class).satisfies(error -> {
            var app = (AppException) error;
            assertThat(app.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
            assertThat(app.getStatus().value()).isEqualTo(400);
            assertThat(app.getMessage()).isEqualTo("Invalid request");
            assertThat(app.getDetails()).singleElement().satisfies(detail -> {
                assertThat(detail.field()).isEqualTo(field);
                assertThat(detail.message()).isNotBlank().doesNotContain("example.test", "test-fixture");
            });
        });
    }

    private void assertError(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, ErrorCode code) {
        assertThatThrownBy(operation).isInstanceOf(AppException.class)
                .satisfies(error -> assertThat(((AppException) error).getErrorCode()).isEqualTo(code));
    }
}

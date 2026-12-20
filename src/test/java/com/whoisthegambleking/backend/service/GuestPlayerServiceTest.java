package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GuestPlayerServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00.123456Z");
    @Mock private PlayerRepository players;
    private final PlayerMapper mapper = Mappers.getMapper(PlayerMapper.class);
    private final PlayerProfileValidator validator = new PlayerProfileValidator();
    private GuestPlayerService service;

    @BeforeEach
    void setUp() {
        service = new GuestPlayerService(players, mapper, validator, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsOnlyGuestWithDefaultAvatarAndSuppliedClockInstant() {
        when(players.save(any(Player.class))).thenAnswer(call -> call.getArgument(0));

        var result = service.create("  Tiến\u00a0   cờ  ", null);

        var captured = ArgumentCaptor.forClass(Player.class);
        verify(players).save(captured.capture());
        var player = captured.getValue();
        assertThat(player.getAccount()).isNull();
        assertThat(player.getRevision()).isZero();
        assertThat(player.getId().version()).isEqualTo(7);
        assertThat(player.getId().variant()).isEqualTo(2);
        assertThat(player.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(result).isEqualTo(mapper.toResponse(player));
        assertThat(result.nickname()).isEqualTo("Tiến cờ");
        assertThat(result.avatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        assertThat(result.createdAt()).isEqualTo(NOW);
        assertThat(result.updatedAt()).isEqualTo(NOW);
        verifyNoMoreInteractions(players);
    }

    @ParameterizedTest
    @EnumSource(AvatarCode.class)
    void preservesEveryExplicitApprovedAvatar(AvatarCode avatar) {
        when(players.save(any(Player.class))).thenAnswer(call -> call.getArgument(0));
        assertThat(service.create("Người chơi", avatar).avatarCode()).isEqualTo(avatar);
    }

    @ParameterizedTest
    @MethodSource("validNicknames")
    void reusesNormalizationAndAllowsValidStorageBoundaries(String raw, String expected) {
        when(players.save(any(Player.class))).thenAnswer(call -> call.getArgument(0));
        assertThat(service.create(raw, null).nickname()).isEqualTo(expected);
    }

    static Stream<Arguments> validNicknames() {
        return Stream.of(
                Arguments.of(Normalizer.normalize("Tiến cờ", Normalizer.Form.NFD), "Tiến cờ"),
                Arguments.of(Normalizer.normalize("ế".repeat(40), Normalizer.Form.NFD), "ế".repeat(40)),
                Arguments.of("\u2003AB\u00a0", "AB"),
                Arguments.of("😀".repeat(20), "😀".repeat(20)),
                Arguments.of(" ".repeat(127) + "AB" + " ".repeat(127), "AB"));
    }

    @ParameterizedTest
    @MethodSource("invalidNicknames")
    void rejectsInvalidInputBeforeSaving(String raw) {
        assertThatThrownBy(() -> service.create(raw, null)).isInstanceOf(AppException.class)
                .satisfies(error -> {
                    var app = (AppException) error;
                    assertThat(app.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
                    assertThat(app.getDetails()).singleElement().satisfies(detail ->
                            assertThat(detail.field()).isEqualTo("nickname"));
                });
        verifyNoInteractions(players);
    }

    static Stream<Arguments> invalidNicknames() {
        return Stream.of(null, "", "   ", "A", "😀", "A\tB", "A\u200dB", "AB\udc00",
                        "Đ".repeat(41), "😀".repeat(21), " ".repeat(255) + "AB")
                .map(value -> Arguments.of((Object) value));
    }

    @Test
    void sameNicknameCreatesDistinctGuestsRatherThanClaimingAnExistingProfile() {
        when(players.save(any(Player.class))).thenAnswer(call -> call.getArgument(0));
        var first = service.create("Same name", null);
        var second = service.create("Same name", null);
        assertThat(first.playerId()).isNotEqualTo(second.playerId());
        assertThat(first.nickname()).isEqualTo(second.nickname());
    }

    @Test
    void propagatesPersistenceFailureInsteadOfReturningSuccessfulProfile() {
        var failure = new IllegalStateException("Persistence test failure");
        when(players.save(any(Player.class))).thenThrow(failure);
        assertThatThrownBy(() -> service.create("Người chơi", null)).isSameAs(failure);
        verify(players).save(any(Player.class));
        verifyNoMoreInteractions(players);
    }
}

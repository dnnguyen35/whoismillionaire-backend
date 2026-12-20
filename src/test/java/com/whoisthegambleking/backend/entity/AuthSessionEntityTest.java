package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthSessionEntityTest {
    private static final Instant NOW = Clock.fixed(Instant.parse("2026-12-06T10:00:00.123456Z"), ZoneOffset.UTC).instant();
    private static final Instant EXPIRY = NOW.plusSeconds(7 * 86400);
    private final Player player = new Player("Private nickname", AvatarCode.AVATAR_01, NOW.minusSeconds(60));

    @ParameterizedTest
    @EnumSource(PrincipalType.class)
    void createsSessionWithSuppliedTimeAndStableIdentity(PrincipalType kind) {
        var session = new AuthSession(player, kind, NOW, EXPIRY);
        assertThat(session.getId().version()).isEqualTo(7);
        assertThat(session.getId().variant()).isEqualTo(2);
        assertThat(session.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(session.getPlayer()).isSameAs(player);
        assertThat(session.getPrincipalType()).isEqualTo(kind);
        assertThat(session.getCreatedAt()).isEqualTo(NOW);
        assertThat(session.getExpiresAt()).isEqualTo(EXPIRY);
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.getRevision()).isZero();
        assertThat(session.toString()).doesNotContain(player.getNickname(), player.getId().toString(), "password", "token");
    }

    @ParameterizedTest
    @ValueSource(strings = {"player", "principalType", "now", "expiresAt"})
    void rejectsMissingConstructorValues(String field) {
        assertThatThrownBy(() -> new AuthSession(field.equals("player") ? null : player,
                field.equals("principalType") ? null : PrincipalType.GUEST,
                field.equals("now") ? null : NOW, field.equals("expiresAt") ? null : EXPIRY))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0})
    void rejectsExpiryAtOrBeforeCreation(long offset) {
        assertThatThrownBy(() -> new AuthSession(player, PrincipalType.GUEST, NOW, NOW.plusSeconds(offset)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<Arguments> activeBoundaries() {
        return Stream.of(Arguments.of(NOW.minusNanos(1), false), Arguments.of(NOW, true),
                Arguments.of(EXPIRY.minusNanos(1), true), Arguments.of(EXPIRY, false),
                Arguments.of(EXPIRY.plusNanos(1), false));
    }

    @ParameterizedTest
    @MethodSource("activeBoundaries")
    void checksCreationAndStrictExpiryWithoutChangingState(Instant time, boolean active) {
        var session = new AuthSession(player, PrincipalType.GUEST, NOW, EXPIRY);
        assertThat(session.isActive(time)).isEqualTo(active);
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.getRevision()).isZero();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 691200})
    void canRevokeAtCreationDuringLifetimeOrAfterExpiry(long seconds) {
        var session = new AuthSession(player, PrincipalType.GUEST, NOW, EXPIRY);
        var id = session.getId();
        Instant revoked = NOW.plusSeconds(seconds);
        session.revoke(revoked);
        assertThat(session.getRevokedAt()).isEqualTo(revoked);
        assertThat(session.isActive(NOW)).isFalse();
        assertThat(session.isActive(revoked)).isFalse();
        assertThat(session.getId()).isEqualTo(id);
        assertThat(session.getPlayer()).isSameAs(player);
        assertThat(session.getPrincipalType()).isEqualTo(PrincipalType.GUEST);
        assertThat(session.getCreatedAt()).isEqualTo(NOW);
        assertThat(session.getExpiresAt()).isEqualTo(EXPIRY);
        assertThat(session.getRevision()).isZero();
    }

    @Test
    void repeatedRevocationKeepsFirstTimestamp() {
        var session = new AuthSession(player, PrincipalType.GUEST, NOW, EXPIRY);
        session.revoke(NOW.plusSeconds(10));
        session.revoke(NOW.plusSeconds(20));
        session.revoke(NOW.plusSeconds(5));
        assertThat(session.getRevokedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(session.getRevision()).isZero();
    }

    @Test
    void invalidRevocationNeverMutatesTheSession() {
        var session = new AuthSession(player, PrincipalType.GUEST, NOW, EXPIRY);
        assertThatThrownBy(() -> session.revoke(NOW.minusNanos(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> session.revoke(null)).isInstanceOf(NullPointerException.class);
        assertThat(session.getRevokedAt()).isNull();
        assertThat(session.isActive(NOW)).isTrue();
        assertThat(session.getRevision()).isZero();
    }

    @Test
    void nullActiveTimeIsRejected() {
        var session = new AuthSession(player, PrincipalType.GUEST, NOW, EXPIRY);
        assertThatThrownBy(() -> session.isActive(null)).isInstanceOf(NullPointerException.class);
    }
}

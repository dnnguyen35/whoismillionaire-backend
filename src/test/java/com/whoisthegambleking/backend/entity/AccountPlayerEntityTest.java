package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class AccountPlayerEntityTest {
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final String EMAIL = "player@example.test";
    private static final String HASH = "{bcrypt}encoded-password-fixture";

    @ParameterizedTest
    @EnumSource(AccountRole.class)
    void newAccountPreservesRoleAndInitializesActiveCredentialsAndTimestamps(AccountRole role) {
        var account = new Account(EMAIL, HASH, role, NOW);

        assertUuid(account.getId());
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getPasswordHash()).isEqualTo(HASH);
        assertThat(account.getRole()).isEqualTo(role);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getRevision()).isZero();
        assertThat(account.getCreatedAt()).isEqualTo(NOW);
        assertThat(account.getUpdatedAt()).isEqualTo(NOW);
        assertThat(account.getPasswordChangedAt()).isEqualTo(NOW);
    }

    @Test
    void guestHasIndependentIdentityAndNoAccount() {
        var player = guest();
        var another = guest();

        assertUuid(player.getId());
        assertThat(player.getId()).isNotEqualTo(another.getId());
        assertThat(player.getAccount()).isNull();
        assertThat(player.getNickname()).isEqualTo("Người chơi");
        assertThat(player.getAvatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        assertThat(player.getRevision()).isZero();
        assertThat(player.getCreatedAt()).isEqualTo(NOW);
        assertThat(player.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void linkingPreservesPlayerIdentityProfileAndCreationTime() {
        var player = guest();
        var playerId = player.getId();
        var later = NOW.plusSeconds(60);
        var account = new Account(EMAIL, HASH, AccountRole.PLAYER, later);

        player.linkAccount(account, later);

        assertThat(player.getAccount()).isSameAs(account);
        assertThat(player.getId()).isEqualTo(playerId);
        assertThat(player.getCreatedAt()).isEqualTo(NOW);
        assertThat(player.getUpdatedAt()).isEqualTo(later);
        assertThat(player.getNickname()).isEqualTo("Người chơi");
        assertThat(player.getAvatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        // Hibernate, not the entity method, increments the optimistic version on flush.
        assertThat(player.getRevision()).isZero();
    }

    @Test
    void immediateRegistrationCanLinkAtCreationInstant() {
        var player = guest();
        var account = account();

        player.linkAccount(account, NOW);

        assertThat(player.getAccount()).isSameAs(account);
        assertThat(player.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void existingLinkCannotBeRepeatedOrReassignedAndRejectedWritesPreserveState() {
        var player = guest();
        var original = account();
        var replacement = account();
        player.linkAccount(original, NOW);

        assertThatIllegalStateException().isThrownBy(() -> player.linkAccount(original, NOW.plusSeconds(1)));
        assertThatIllegalStateException().isThrownBy(() -> player.linkAccount(replacement, NOW.plusSeconds(2)));

        assertThat(player.getAccount()).isSameAs(original);
        assertThat(player.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void invalidLinkArgumentsLeaveGuestUnchanged() {
        var player = guest();
        var account = account();

        assertThatNullPointerException().isThrownBy(() -> player.linkAccount(null, NOW));
        assertThatNullPointerException().isThrownBy(() -> player.linkAccount(account, null));
        assertThatIllegalArgumentException().isThrownBy(() -> player.linkAccount(account, NOW.minusNanos(1)));

        assertThat(player.getAccount()).isNull();
        assertThat(player.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void entityStringRepresentationsDoNotExposeCredentialsOrProfileGraph() {
        var account = account();
        var player = guest();
        player.linkAccount(account, NOW);

        assertThat(account.toString()).doesNotContain(EMAIL, HASH);
        assertThat(player.toString()).doesNotContain(EMAIL, HASH, player.getNickname(), account.toString());
    }

    private Account account() {
        return new Account(EMAIL, HASH, AccountRole.PLAYER, NOW);
    }

    private Player guest() {
        return new Player("Người chơi", AvatarCode.AVATAR_01, NOW);
    }

    private void assertUuid(UUID id) {
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
    }
}

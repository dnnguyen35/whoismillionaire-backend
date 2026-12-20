package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

class PlayerMapperTest {
    private final PlayerMapper mapper = Mappers.getMapper(PlayerMapper.class);
    private final Instant now = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void mapsGuestProfileFieldsWithoutAnAccount() {
        var player = new Player("Người chơi", AvatarCode.AVATAR_12, now);
        var response = mapper.toResponse(player);
        assertThat(response.playerId()).isEqualTo(player.getId());
        assertThat(response.nickname()).isEqualTo(player.getNickname());
        assertThat(response.avatarCode()).isEqualTo(AvatarCode.AVATAR_12);
        assertThat(response.createdAt()).isEqualTo(now);
        assertThat(response.updatedAt()).isEqualTo(now);
    }

    @Test
    void linkedProfileNeverDereferencesAccountAndJsonContainsOnlyPublicFields() {
        var player = new Player("Người chơi", AvatarCode.AVATAR_01, now);
        player.linkAccount(new Account("hidden@example.test", "{bcrypt}hidden", AccountRole.ADMIN, now), now);
        var guarded = spy(player);
        doThrow(new AssertionError("Mapper must not load credentials")).when(guarded).getAccount();

        var response = mapper.toResponse(guarded);
        var json = JsonMapper.builder().build();
        String serialized = json.writeValueAsString(response);
        assertThat(json.readValue(serialized, Map.class).keySet())
                .containsExactlyInAnyOrder("playerId", "nickname", "avatarCode", "createdAt", "updatedAt");
        assertThat(serialized).doesNotContain("accountId", "passwordHash", "revision", "hidden@example.test", "bcrypt", "ADMIN");
    }

    @Test
    void nullPlayerMapsToNull() {
        assertThat(mapper.toResponse(null)).isNull();
    }
}

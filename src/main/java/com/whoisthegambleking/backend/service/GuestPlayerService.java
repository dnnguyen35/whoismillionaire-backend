package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

@Service
public class GuestPlayerService {
    private final PlayerRepository players;
    private final PlayerMapper mapper;
    private final PlayerProfileValidator validator;
    private final Clock clock;

    public GuestPlayerService(PlayerRepository players, PlayerMapper mapper,
                              PlayerProfileValidator validator, Clock clock) {
        this.players = players;
        this.mapper = mapper;
        this.validator = validator;
        this.clock = clock;
    }

    // Internal persistence operation. The future auth orchestrator owns credentials
    // and calls this within the transaction that also creates the login session.
    @Transactional
    public PlayerProfileResponse create(String nickname, AvatarCode avatarCode) {
        String normalized = validator.normalizeNickname(nickname);
        var avatar = avatarCode == null ? AvatarCode.AVATAR_01 : avatarCode;
        var player = new Player(normalized, avatar, clock.instant());
        return mapper.toResponse(players.save(player));
    }
}

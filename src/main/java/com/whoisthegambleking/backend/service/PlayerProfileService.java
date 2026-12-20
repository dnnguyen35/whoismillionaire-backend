package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.PlayerProfileUpdateRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse.ValidationDetail;
import com.whoisthegambleking.backend.dto.response.PlayerProfileResponse;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerMapper;
import com.whoisthegambleking.backend.repository.PlayerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class PlayerProfileService {
    private final PlayerRepository players;
    private final PlayerMapper mapper;
    private final PlayerProfileValidator validator;
    private final Clock clock;

    public PlayerProfileService(PlayerRepository players, PlayerMapper mapper,
                                PlayerProfileValidator validator, Clock clock) {
        this.players = players;
        this.mapper = mapper;
        this.validator = validator;
        this.clock = clock;
    }

    // This ID must come from the validated current-player principal, never HTTP input.
    public PlayerProfileResponse get(UUID authenticatedPlayerId) {
        requireIdentity(authenticatedPlayerId);
        return mapper.toResponse(findPlayer(authenticatedPlayerId));
    }

    public PlayerProfileResponse getCurrent(PlayerPrincipal principal) {
        return mapper.toResponse(findCurrentPlayer(principal));
    }

    public List<AvatarCode> avatarOptions(PlayerPrincipal principal) {
        findCurrentPlayer(principal);
        return List.of(AvatarCode.values());
    }

    @Transactional
    public PlayerProfileResponse updateCurrent(PlayerPrincipal principal, PlayerProfileUpdateRequest request) {
        var player = findCurrentPlayer(principal);
        String nickname = validateRequest(request);
        return updatePlayer(player, nickname, request.avatarCode());
    }

    @Transactional
    public PlayerProfileResponse update(UUID authenticatedPlayerId, PlayerProfileUpdateRequest request) {
        requireIdentity(authenticatedPlayerId);
        String nickname = validateRequest(request);
        return updatePlayer(findPlayer(authenticatedPlayerId), nickname, request.avatarCode());
    }

    private String validateRequest(PlayerProfileUpdateRequest request) {
        if (request == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        String nickname = validator.normalizeNickname(request.nickname());
        if (request.avatarCode() == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.getMessage(),
                    List.of(new ValidationDetail("avatarCode", "Avatar code is required")));
        }
        return nickname;
    }

    private PlayerProfileResponse updatePlayer(Player player, String nickname, AvatarCode avatar) {
        player.updateProfile(nickname, avatar, clock.instant());
        // The managed entity is updated by dirty checking; Hibernate owns revision.
        return mapper.toResponse(player);
    }

    private void requireIdentity(UUID authenticatedPlayerId) {
        if (authenticatedPlayerId == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
    }

    private Player findPlayer(UUID id) {
        return players.findById(id).orElseThrow(() -> new AppException(ErrorCode.PLAYER_NOT_FOUND));
    }

    private Player findCurrentPlayer(PlayerPrincipal principal) {
        if (principal == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        requireIdentity(principal.playerId());
        var player = findPlayer(principal.playerId());
        var account = player.getAccount();
        boolean ownedGuest = principal.principalType() == PrincipalType.GUEST
                && principal.accountId() == null && account == null;
        boolean ownedAccount = principal.principalType() == PrincipalType.ACCOUNT
                && account != null && account.getId().equals(principal.accountId());
        if (!ownedGuest && !ownedAccount) throw new AppException(ErrorCode.FORBIDDEN);
        return player;
    }
}

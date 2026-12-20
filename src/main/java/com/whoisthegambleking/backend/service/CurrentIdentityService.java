package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CurrentIdentityService {
    private final LoginIdentityRepository identities;

    public CurrentIdentityService(LoginIdentityRepository identities) { this.identities = identities; }

    // Shared by session, password and administrative mutations; caller owns the transaction.
    @Transactional(propagation = Propagation.MANDATORY)
    public Player lock(PlayerPrincipal principal) {
        if (principal == null || principal.playerId() == null || principal.authSessionId() == null) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        var player = identities.lockCurrentPlayer(principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (player.getAccount() == null) {
            if (principal.principalType() != PrincipalType.GUEST || principal.accountId() != null) {
                throw new AppException(ErrorCode.FORBIDDEN);
            }
        } else {
            var account = identities.lockCurrentAccount(player.getAccount().getId())
                    .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
            if (principal.principalType() != PrincipalType.ACCOUNT || !account.getId().equals(principal.accountId())) {
                throw new AppException(ErrorCode.FORBIDDEN);
            }
        }
        return player;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Player lockActiveAccount(PlayerPrincipal principal) {
        var player = lock(principal);
        if (player.getAccount() == null) throw new AppException(ErrorCode.FORBIDDEN);
        if (player.getAccount().getStatus() != AccountStatus.ACTIVE) throw new AppException(ErrorCode.FORBIDDEN);
        return player;
    }
}

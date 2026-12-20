package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.PrincipalType;

import java.security.Principal;
import java.util.UUID;

public record PlayerPrincipal(UUID playerId, PrincipalType principalType, UUID accountId,
                              UUID authSessionId, AccountRole role) implements Principal {
    @Override
    public String getName() {
        return playerId.toString();
    }
}

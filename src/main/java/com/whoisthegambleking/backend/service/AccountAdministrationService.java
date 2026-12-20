package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AccountStatusResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AccountAdministrationMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.stream.Stream;

@Service
public class AccountAdministrationService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository tokens;
    private final SessionManagementService sessions;
    private final PasswordRecoveryService recovery;
    private final AdminAuditLogRepository audits;
    private final AccountAdministrationMapper mapper;
    private final Clock clock;

    public AccountAdministrationService(LoginIdentityRepository identities, RefreshTokenRepository tokens,
            SessionManagementService sessions, PasswordRecoveryService recovery, AdminAuditLogRepository audits,
            AccountAdministrationMapper mapper, Clock clock) {
        this.identities = identities;
        this.tokens = tokens;
        this.sessions = sessions;
        this.recovery = recovery;
        this.audits = audits;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AccountStatusResponse changeStatus(PlayerPrincipal principal, UUID accountId, AccountStatus status) {
        if (principal == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || principal.playerId() == null || principal.accountId() == null || principal.authSessionId() == null) throw denied();
        if (accountId == null || status == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        if (accountId.equals(principal.accountId()) && status == AccountStatus.LOCKED) throw denied();
        UUID targetPlayerId = identities.findPlayerIdByAccountId(accountId)
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));
        var players = new LinkedHashMap<UUID, Player>();
        Stream.of(principal.playerId(), targetPlayerId).distinct().sorted(Comparator.comparing(UUID::toString))
                .forEach(id -> players.put(id, identities.lockCurrentPlayer(id).orElseThrow(this::denied)));
        var actorPlayer = players.get(principal.playerId());
        var targetPlayer = players.get(targetPlayerId);
        if (actorPlayer.getAccount() == null || !actorPlayer.getAccount().getId().equals(principal.accountId())
                || targetPlayer.getAccount() == null || !targetPlayer.getAccount().getId().equals(accountId)) throw denied();
        var accounts = new LinkedHashMap<UUID, Account>();
        players.values().stream().map(p -> p.getAccount().getId()).distinct().sorted(Comparator.comparing(UUID::toString))
                .forEach(id -> accounts.put(id, identities.lockCurrentAccount(id).orElseThrow(this::denied)));
        var actor = accounts.get(principal.accountId());
        if (actor.getRole() != AccountRole.ADMIN || actor.getStatus() != AccountStatus.ACTIVE) throw denied();
        if (!tokens.findFamilyIds(actorPlayer.getId()).contains(principal.authSessionId())) throw denied();
        var family = tokens.lockCurrentFamily(principal.authSessionId(), actorPlayer.getId()).orElseThrow(this::denied);
        var now = clock.instant();
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(now)) throw denied();
        var target = accounts.get(accountId);
        var previous = target.getStatus();
        if (previous != status) {
            target.changeStatus(status, now);
            if (status == AccountStatus.LOCKED) {
                recovery.invalidate(accountId);
                sessions.lockAll(targetPlayerId).forEach(f -> f.revoke(now));
            }
            audits.save(new AdminAuditLog(principal.playerId().toString(), "ACCOUNT_STATUS_CHANGED", accountId.toString(),
                    previous + " -> " + status, now));
        }
        return mapper.toResponse(target);
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
}

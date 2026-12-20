package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AuthSessionResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AuthSessionMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Service
public class SessionManagementService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository tokens;
    private final AuthSessionMapper mapper;
    private final Clock clock;

    public SessionManagementService(CurrentIdentityService identities, AuthSessionRepository families,
                                    RefreshTokenRepository tokens, AuthSessionMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.tokens = tokens;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public PageResponse<AuthSessionResponse> list(PlayerPrincipal principal, int page, int size) {
        if (page < 0 || page > 100000 || size < 1 || size > 100) throw new AppException(ErrorCode.INVALID_FILTER);
        identities.lock(principal);
        requireCurrent(principal, true);
        var paging = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        return PageResponse.from(families.findByPlayerId(principal.playerId(), paging)
                .map(f -> mapper.toResponse(f, principal.authSessionId())));
    }

    @Transactional
    public void logout(PlayerPrincipal principal) {
        identities.lock(principal);
        // Repeated current-session logout is idempotent while its access JWT is valid.
        requireCurrent(principal, false).revoke(clock.instant());
    }

    @Transactional
    public void logoutAll(PlayerPrincipal principal) {
        identities.lock(principal);
        var owned = lockAll(principal.playerId());
        var current = owned.stream().filter(f -> f.getId().equals(principal.authSessionId())).findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (current.getPrincipalType() != principal.principalType() || !current.isActive(clock.instant())) throw new AppException(ErrorCode.UNAUTHENTICATED);
        owned.forEach(f -> f.revoke(clock.instant()));
    }

    @Transactional
    public boolean revoke(PlayerPrincipal principal, UUID sessionId) {
        identities.lock(principal);
        // Check ownership before locking a target, preventing foreign-family lock ordering.
        if (sessionId == null || !tokens.findFamilyIds(principal.playerId()).contains(sessionId)) {
            throw new AppException(ErrorCode.SESSION_NOT_FOUND);
        }
        var locked = java.util.stream.Stream.of(principal.authSessionId(), sessionId).distinct()
                .sorted(java.util.Comparator.comparing(UUID::toString))
                .map(id -> tokens.lockCurrentFamily(id, principal.playerId())
                        .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED))).toList();
        var current = locked.stream().filter(f -> f.getId().equals(principal.authSessionId())).findFirst().orElseThrow();
        if (current.getPrincipalType() != principal.principalType() || !current.isActive(clock.instant())) throw new AppException(ErrorCode.UNAUTHENTICATED);
        locked.stream().filter(f -> f.getId().equals(sessionId)).findFirst().orElseThrow().revoke(clock.instant());
        return principal.authSessionId().equals(sessionId);
    }

    // Caller has player/account locks; scalar discovery then fresh family locks in stable order.
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public List<AuthSession> lockAll(UUID playerId) {
        return tokens.findFamilyIds(playerId).stream().map(id -> tokens.lockCurrentFamily(id, playerId)
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED))).toList();
    }

    private AuthSession requireCurrent(PlayerPrincipal principal, boolean active) {
        var family = tokens.lockCurrentFamily(principal.authSessionId(), principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (family.getPrincipalType() != principal.principalType() || active && !family.isActive(clock.instant())) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        return family;
    }
}

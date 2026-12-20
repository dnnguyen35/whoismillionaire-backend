package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioUploadPolicyResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AudioUploadPolicyMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AudioUploadPolicyRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;

@Service
public class AudioUploadPolicyService {
    public static final long DEFAULT_MAX_UPLOAD_BYTES = 20L * 1024 * 1024;
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AudioUploadPolicyRepository policies;
    private final AdminAuditLogRepository audits;
    private final AudioUploadPolicyMapper mapper;
    private final AudioStorageProperties properties;
    private final Clock clock;

    public AudioUploadPolicyService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AudioUploadPolicyRepository policies, AdminAuditLogRepository audits, AudioUploadPolicyMapper mapper,
            AudioStorageProperties properties, Clock clock) {
        this.identities = identities;
        this.sessions = sessions;
        this.policies = policies;
        this.audits = audits;
        this.mapper = mapper;
        this.properties = properties;
        this.clock = clock;
    }

    // Fresh identity and policy locks are shared with mutation, so this is not read-only.
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadPolicyResponse get(PlayerPrincipal principal) {
        var admin = requireCurrentAdmin(principal);
        var policy = policies.lockCurrent().orElse(null);
        requireActive(admin.family(), clock.instant());
        return response(policy);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadPolicyResponse change(PlayerPrincipal principal, Long maxUploadBytes, Long expectedRevision) {
        var admin = requireCurrentAdmin(principal);
        if (maxUploadBytes == null || expectedRevision == null || expectedRevision < 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (maxUploadBytes <= 0 || maxUploadBytes > properties.serverMaxBytes()) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Upload limit must be positive and not exceed the server ceiling");
        }
        var policy = policies.lockCurrent().orElse(null);
        var now = clock.instant();
        requireActive(admin.family(), now);
        long revision = policy == null ? 0 : policy.getRevision();
        if (revision != expectedRevision || (policy != null && now.isBefore(policy.getUpdatedAt()))) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        long previous = policy == null ? DEFAULT_MAX_UPLOAD_BYTES : policy.getMaxUploadBytes();
        if (previous == maxUploadBytes) return response(policy);
        if (policy == null) {
            try {
                // Establish revision zero before the first value change; its final revision is one.
                policy = policies.saveAndFlush(new AudioUploadPolicy(DEFAULT_MAX_UPLOAD_BYTES, admin.account(), now));
            } catch (DataIntegrityViolationException failure) {
                if (isUniqueInsertConflict(failure)) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
                throw failure;
            }
            now = clock.instant(); // An insert can wait on the singleton UNIQUE constraint.
            requireActive(admin.family(), now);
            if (now.isBefore(policy.getUpdatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        policy.changeMaxUploadBytes(maxUploadBytes, admin.account(), now);
        audits.save(new AdminAuditLog(principal.playerId().toString(), "AUDIO_UPLOAD_LIMIT_CHANGED", policy.getId().toString(),
                "Audio upload limit bytes: " + previous + " -> " + maxUploadBytes, now));
        policies.flush();
        return response(policy);
    }

    private AudioUploadPolicyResponse response(AudioUploadPolicy policy) {
        long maximum = policy == null ? DEFAULT_MAX_UPLOAD_BYTES : policy.getMaxUploadBytes();
        return mapper.toResponse(policy, maximum, properties.serverMaxBytes());
    }

    private AdminContext requireCurrentAdmin(PlayerPrincipal principal) {
        if (principal == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || principal.playerId() == null || principal.accountId() == null || principal.authSessionId() == null) throw denied();
        var player = identities.lockCurrentPlayer(principal.playerId()).orElseThrow(this::denied);
        if (player.getAccount() == null || !player.getAccount().getId().equals(principal.accountId())) throw denied();
        var account = identities.lockCurrentAccount(principal.accountId()).orElseThrow(this::denied);
        if (account.getRole() != AccountRole.ADMIN || account.getStatus() != AccountStatus.ACTIVE) throw denied();
        if (!sessions.findFamilyIds(player.getId()).contains(principal.authSessionId())) throw denied();
        var family = sessions.lockCurrentFamily(principal.authSessionId(), player.getId()).orElseThrow(this::denied);
        requireActive(family, clock.instant());
        return new AdminContext(account, family);
    }

    private void requireActive(AuthSession family, Instant now) {
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(now)) throw denied();
    }

    private boolean isUniqueInsertConflict(DataIntegrityViolationException failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState())) return true;
        }
        return false;
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
    private record AdminContext(Account account, AuthSession family) {}
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioUploadAcceptanceResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage.PromotedAudio;
import com.whoisthegambleking.backend.mapper.AudioUploadAcceptanceMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioUploadPolicyRepository;
import com.whoisthegambleking.backend.repository.AudioUploadTicketRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** SQL acceptance only. Remote validation/promotion and compensation belong to the caller. */
@Service
public class AudioUploadAcceptanceService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AudioUploadPolicyRepository policies;
    private final AudioUploadTicketRepository tickets;
    private final AudioAssetRepository assets;
    private final AudioAssetLocationRepository locations;
    private final AdminAuditLogRepository audits;
    private final AudioStorageProperties properties;
    private final AudioUploadAcceptanceMapper mapper;
    private final Clock clock;

    public AudioUploadAcceptanceService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AudioUploadPolicyRepository policies, AudioUploadTicketRepository tickets, AudioAssetRepository assets,
            AudioAssetLocationRepository locations, AdminAuditLogRepository audits, AudioStorageProperties properties,
            AudioUploadAcceptanceMapper mapper, Clock clock) {
        this.identities = identities;
        this.sessions = sessions;
        this.policies = policies;
        this.tickets = tickets;
        this.assets = assets;
        this.locations = locations;
        this.audits = audits;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** Internal snapshot only; the caller must finish this transaction before remote I/O. */
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public Preparation prepare(PlayerPrincipal principal, UUID ticketId) {
        var admin = requireCurrentAdmin(principal);
        if (ticketId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var policy = policies.lockCurrent().orElse(null);
        var ticket = tickets.lockCurrent(ticketId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND));
        var now = clock.instant();
        requireActive(admin.family(), now);
        requireOwner(ticket, admin);
        if (ticket.getStatus() == AudioUploadTicketStatus.COMPLETED) {
            return new Preparation(null, 0, mapper.toResponse(ticket, true));
        }
        requirePendingTime(ticket, now);
        requireConfiguredLocation(ticket);
        if (policy != null && now.isBefore(policy.getUpdatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        long limit = policy == null ? AudioUploadPolicyService.DEFAULT_MAX_UPLOAD_BYTES : policy.getMaxUploadBytes();
        // Adapter reads scalar IDs only; initialize all three bindings within this transaction.
        ticket.getUploadedByAccount().getId();
        ticket.getAuthSession().getId();
        ticket.getAdvisorResponse().getId();
        return new Preparation(ticket, Math.min(limit, properties.serverMaxBytes()), null);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadAcceptanceResponse accept(PlayerPrincipal principal, UUID ticketId, PromotedAudio promotion) {
        return acceptInternal(principal, ticketId, promotion);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadAcceptanceResponse accept(PlayerPrincipal principal, UUID ticketId, PromotedAudio promotion,
                                                AcceptanceAttempt attempt) {
        TransactionSynchronizationManager.registerSynchronization(Objects.requireNonNull(attempt));
        return acceptInternal(principal, ticketId, promotion);
    }

    /** Authorize one expired staging key; this commits audit intent before any remote deletion. */
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadTicket prepareStagingCleanup(PlayerPrincipal principal, UUID ticketId) {
        var admin = requireCurrentAdmin(principal);
        if (ticketId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var ticket = tickets.lockCurrent(ticketId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND));
        var now = clock.instant();
        requireActive(admin.family(), now);
        requireConfiguredLocation(ticket);
        if (now.isBefore(ticket.getCreatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        if (now.isBefore(ticket.getExpiresAt())) throw new AppException(ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED);
        audits.save(new AdminAuditLog(principal.playerId().toString(), "AUDIO_STAGING_CLEANUP_REQUESTED", ticketId.toString(),
                "Requested expired audio staging cleanup", now));
        tickets.flush();
        return ticket;
    }

    private AudioUploadAcceptanceResponse acceptInternal(PlayerPrincipal principal, UUID ticketId, PromotedAudio promotion) {
        var admin = requireCurrentAdmin(principal);
        if (ticketId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        // Shared order with policy mutation; no remote I/O occurs under any of these locks.
        var policy = policies.lockCurrent().orElse(null);
        var ticket = tickets.lockCurrent(ticketId).orElseThrow(() -> new AppException(ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND));
        var now = clock.instant();
        requireActive(admin.family(), now);
        requireOwner(ticket, admin);
        if (promotion != null) requireBinding(ticket, promotion);
        if (ticket.getStatus() == AudioUploadTicketStatus.COMPLETED) {
            // A losing promotion is not accepted; caller can compensate only that unused owned object.
            return mapper.toResponse(ticket, true);
        }
        requirePendingTime(ticket, now);
        if (promotion == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        requireConfiguredLocation(ticket);
        if (promotion.identity().createdAt().isBefore(ticket.getCreatedAt()) || promotion.identity().createdAt().isAfter(now)
                || (policy != null && now.isBefore(policy.getUpdatedAt()))) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        long configuredLimit = policy == null ? AudioUploadPolicyService.DEFAULT_MAX_UPLOAD_BYTES : policy.getMaxUploadBytes();
        long acceptedLimit = Math.min(configuredLimit, properties.serverMaxBytes());
        if (promotion.byteSize() > acceptedLimit) throw new AppException(ErrorCode.AUDIO_FILE_TOO_LARGE);
        if (policy == null) {
            try {
                policy = policies.saveAndFlush(new AudioUploadPolicy(AudioUploadPolicyService.DEFAULT_MAX_UPLOAD_BYTES, admin.account(), now));
            } catch (DataIntegrityViolationException failure) {
                if (isUniqueInsertConflict(failure)) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
                throw failure;
            }
            now = clock.instant();
            requireActive(admin.family(), now);
            requirePendingTime(ticket, now);
            if (now.isBefore(policy.getUpdatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        var asset = assets.saveAndFlush(new AudioAsset(promotion.identity(), ticket.getAdvisorResponse(), policy,
                promotion.byteSize(), acceptedLimit, promotion.durationMillis(), promotion.sha256(), admin.account()));
        var location = locations.saveAndFlush(new AudioAssetLocation(asset, promotion.endpoint(), promotion.bucket()));
        now = clock.instant(); // Inserts/FK checks may have waited; expiry is authoritative at acceptance.
        requireActive(admin.family(), now);
        requirePendingTime(ticket, now);
        if (now.isBefore(asset.getCreatedAt()) || now.isBefore(policy.getUpdatedAt())) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        ticket.complete(location, now);
        audits.save(new AdminAuditLog(principal.playerId().toString(), "AUDIO_UPLOAD_FINALIZED", asset.getId().toString(),
                "Finalized audio upload", now));
        tickets.flush();
        return mapper.toResponse(ticket, false);
    }

    private void requireOwner(AudioUploadTicket ticket, AdminContext admin) {
        if (!ticket.getUploadedByAccount().getId().equals(admin.account().getId())
                || !ticket.getAuthSession().getId().equals(admin.family().getId())) throw denied();
    }

    private void requireConfiguredLocation(AudioUploadTicket ticket) {
        if (!Objects.equals(properties.endpoint(), ticket.getEndpoint()) || !Objects.equals(properties.bucket(), ticket.getBucket())) {
            throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        }
    }

    private void requireBinding(AudioUploadTicket ticket, PromotedAudio promotion) {
        if (!ticket.getId().equals(promotion.ticketId())
                || !ticket.getUploadedByAccount().getId().equals(promotion.uploaderId())
                || !ticket.getAuthSession().getId().equals(promotion.familyId())
                || !ticket.getAdvisorResponse().getId().equals(promotion.responseId())
                || !ticket.getEndpoint().equals(promotion.endpoint()) || !ticket.getBucket().equals(promotion.bucket())
                || !(promotion.identity().id() + ".mp3").equals(promotion.key())) {
            throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        }
    }

    private void requirePendingTime(AudioUploadTicket ticket, Instant now) {
        if (now.isBefore(ticket.getCreatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        if (!now.isBefore(ticket.getExpiresAt())) throw new AppException(ErrorCode.AUDIO_UPLOAD_EXPIRED);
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

    /** Internal handoff, never an HTTP contract. Completed preparations carry no storage ticket. */
    public record Preparation(AudioUploadTicket ticket, long validationMaxBytes, AudioUploadAcceptanceResponse completed) {}

    /** Per-invocation completion evidence: an exception alone does not prove SQL rollback. */
    public static final class AcceptanceAttempt implements TransactionSynchronization {
        private int completionStatus = STATUS_UNKNOWN;

        @Override public void afterCompletion(int status) { completionStatus = status; }
        public boolean wasRolledBack() { return completionStatus == STATUS_ROLLED_BACK; }
        public boolean wasCommitted() { return completionStatus == STATUS_COMMITTED; }
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
    private record AdminContext(Account account, AuthSession family) {}
}

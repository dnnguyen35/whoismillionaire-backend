package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioUploadTicketResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudioUploadTicketMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AudioUploadTicketRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class AudioUploadInitiationService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AdvisorResponseRepository responses;
    private final AudioUploadTicketRepository tickets;
    private final AdminAuditLogRepository audits;
    private final ObjectProvider<R2AudioStorage> storage;
    private final AudioStorageProperties properties;
    private final AudioUploadTicketMapper mapper;
    private final Clock clock;

    public AudioUploadInitiationService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AdvisorResponseRepository responses, AudioUploadTicketRepository tickets, AdminAuditLogRepository audits,
            ObjectProvider<R2AudioStorage> storage, AudioStorageProperties properties, AudioUploadTicketMapper mapper, Clock clock) {
        this.identities = identities;
        this.sessions = sessions;
        this.responses = responses;
        this.tickets = tickets;
        this.audits = audits;
        this.storage = storage;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadTicketResponse initiate(PlayerPrincipal principal, UUID responseId, UUID requestId) {
        var admin = requireCurrentAdmin(principal);
        if (responseId == null || requestId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var previous = tickets.findByUploaderAndRequestId(admin.account().getId(), requestId);
        if (previous.isPresent()) {
            var ticket = tickets.lockCurrent(previous.get().getId())
                    .orElseThrow(() -> new AppException(ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND));
            requireActive(admin.family(), clock.instant());
            if (!ticket.getUploadedByAccount().getId().equals(admin.account().getId())
                    || !ticket.getAuthSession().getId().equals(admin.family().getId())) throw denied();
            if (!ticket.getAdvisorResponse().getId().equals(responseId)) throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            if (ticket.getStatus() == AudioUploadTicketStatus.COMPLETED) return mapper.toResponse(ticket, null, true);
            requirePendingTime(ticket, clock.instant());
            var signed = sign(ticket);
            requireActive(admin.family(), clock.instant());
            requirePendingTime(ticket, clock.instant());
            return mapper.toResponse(ticket, signed, true);
        }
        var backend = requireStorage();
        var response = responses.findById(responseId).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND));
        var now = clock.instant();
        requireActive(admin.family(), now);
        var expiresAt = now.plus(properties.uploadUrlTtl());
        if (admin.family().getExpiresAt().isBefore(expiresAt)) expiresAt = admin.family().getExpiresAt();
        if (Duration.between(now, expiresAt).getSeconds() < 1) throw new AppException(ErrorCode.AUDIO_UPLOAD_EXPIRED);
        AudioUploadTicket ticket;
        try {
            ticket = tickets.saveAndFlush(new AudioUploadTicket(admin.account(), admin.family(), response, requestId,
                    properties.endpoint(), properties.bucket(), now, expiresAt));
        } catch (DataIntegrityViolationException failure) {
            if (isUniqueInsertConflict(failure)) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
            throw failure;
        }
        requireActive(admin.family(), clock.instant());
        requirePendingTime(ticket, clock.instant());
        // Configured R2 presigning uses static credentials/local CPU, never remote object I/O.
        var signed = backend.presignUpload(ticket.getId(), ticket.getExpiresAt());
        if (signed == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        now = clock.instant();
        requireActive(admin.family(), now);
        requirePendingTime(ticket, now);
        audits.save(new AdminAuditLog(principal.playerId().toString(), "AUDIO_UPLOAD_INITIATED", ticket.getId().toString(),
                "Created audio upload ticket", now));
        tickets.flush();
        return mapper.toResponse(ticket, signed, false);
    }

    private R2AudioStorage.SignedRequest sign(AudioUploadTicket ticket) {
        var backend = requireStorage();
        if (!java.util.Objects.equals(properties.endpoint(), ticket.getEndpoint())
                || !java.util.Objects.equals(properties.bucket(), ticket.getBucket())) {
            throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        }
        var signed = backend.presignUpload(ticket.getId(), ticket.getExpiresAt());
        if (signed == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        return signed;
    }

    private R2AudioStorage requireStorage() {
        var backend = storage.getIfAvailable();
        if (backend == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        return backend;
    }

    private void requirePendingTime(AudioUploadTicket ticket, Instant now) {
        if (now.isBefore(ticket.getCreatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        if (Duration.between(now, ticket.getExpiresAt()).getSeconds() < 1) throw new AppException(ErrorCode.AUDIO_UPLOAD_EXPIRED);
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

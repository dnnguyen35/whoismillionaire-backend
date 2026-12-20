package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudioUploadAcceptanceResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.service.AudioUploadAcceptanceService.AcceptanceAttempt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

@Service
public class AudioUploadFinalizationService {
    private static final Logger log = LoggerFactory.getLogger(AudioUploadFinalizationService.class);
    private final AudioUploadAcceptanceService acceptance;
    private final ObjectProvider<R2AudioStorage> storageProvider;
    private final Clock clock;

    public AudioUploadFinalizationService(AudioUploadAcceptanceService acceptance,
                                          ObjectProvider<R2AudioStorage> storageProvider, Clock clock) {
        this.acceptance = acceptance;
        this.storageProvider = storageProvider;
        this.clock = clock;
    }

    // Fail before preparation/I/O if a caller holds a transaction, including identity locks.
    @Transactional(propagation = Propagation.NEVER)
    @PreAuthorize("hasRole('ADMIN')")
    public AudioUploadAcceptanceResponse finalizeUpload(PlayerPrincipal principal, UUID ticketId) {
        var prepared = acceptance.prepare(principal, ticketId);
        if (prepared.completed() != null) return prepared.completed();
        var storage = storageProvider.getIfAvailable();
        if (storage == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        var ticket = prepared.ticket();
        var audio = storage.readAndValidate(ticket, prepared.validationMaxBytes());
        var now = clock.instant();
        if (now.isBefore(ticket.getCreatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        if (!now.isBefore(ticket.getExpiresAt())) throw new AppException(ErrorCode.AUDIO_UPLOAD_EXPIRED);
        // The candidate/receipt is private to this invocation; never share it between attempts.
        var promotion = storage.promote(ticket, AudioAsset.newIdentity(now), audio);
        var attempt = new AcceptanceAttempt();
        AudioUploadAcceptanceResponse result;
        try {
            result = acceptance.accept(principal, ticketId, promotion, attempt);
        } catch (RuntimeException failure) {
            if (attempt.wasRolledBack()) removeUnused(storage, promotion);
            throw failure;
        }
        if (!result.assetId().equals(promotion.identity().id())) removeUnused(storage, promotion);
        if (attempt.wasCommitted()) removeStaging(storage, ticket);
        return result;
    }

    private void removeStaging(R2AudioStorage storage, AudioUploadTicket ticket) {
        try {
            storage.deleteStaging(ticket);
        } catch (RuntimeException failure) {
            if (failure instanceof AppException application && application.getErrorCode() == ErrorCode.AUDIO_OBJECT_NOT_FOUND) return;
            // Acceptance is already committed; retain its result and leave staging to lifecycle/maintenance.
            log.warn("Audio staging for ticket {} requires deferred cleanup", ticket.getId());
        }
    }

    private void removeUnused(R2AudioStorage storage, R2AudioStorage.PromotedAudio promotion) {
        try {
            storage.deletePromoted(promotion);
        } catch (RuntimeException failure) {
            // Preserve the acceptance result/original error; never log SDK details or signed URLs.
            log.warn("Unused audio promotion {} requires deferred cleanup", promotion.identity().id());
        }
    }
}

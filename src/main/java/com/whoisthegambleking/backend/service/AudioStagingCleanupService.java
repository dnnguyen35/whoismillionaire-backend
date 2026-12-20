package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

@Service
public class AudioStagingCleanupService {
    private final AudioUploadAcceptanceService acceptance;
    private final ObjectProvider<R2AudioStorage> storage;
    private final Clock clock;

    public AudioStagingCleanupService(AudioUploadAcceptanceService acceptance, ObjectProvider<R2AudioStorage> storage, Clock clock) {
        this.acceptance = acceptance; this.storage = storage; this.clock = clock;
    }

    @Transactional(propagation = Propagation.NEVER)
    @PreAuthorize("hasRole('ADMIN')")
    public void cleanup(PlayerPrincipal principal, UUID ticketId) {
        var ticket = acceptance.prepareStagingCleanup(principal, ticketId);
        var adapter = storage.getIfAvailable();
        if (adapter == null) throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        if (clock.instant().isBefore(ticket.getExpiresAt())) throw new AppException(ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED);
        try {
            adapter.deleteStaging(ticket);
        } catch (AppException failure) {
            if (failure.getErrorCode() != ErrorCode.AUDIO_OBJECT_NOT_FOUND) throw failure;
        }
    }
}

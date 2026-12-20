package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class AudioStagingCleanupIntegrationTest extends AudioFlowSupport {
    @Autowired private AudioStagingCleanupService service;

    @ParameterizedTest @ValueSource(booleans={false,true})
    void deletesOnlyExpiredStagingOutsideSqlWhilePreservingPendingOrAcceptedHistory(boolean completed) throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        UUID asset = completed ? finalization.finalizeUpload(actor,ticket).assetId() : null;
        audioNow = NOW.plusSeconds(300); var before = snapshot(); var selected = new AtomicReference<String>();
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(entities.isJoinedToTransaction()).isFalse();
            com.whoisthegambleking.backend.entity.AudioUploadTicket candidate = call.getArgument(0);
            selected.set(candidate.getStagingKey());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_STAGING_CLEANUP_REQUESTED'",Integer.class)).isEqualTo(1);
            return null;
        }).when(audioStorage).deleteStaging(any());
        service.cleanup(actor,ticket);
        assertThat(selected.get()).isEqualTo("staging/"+ticket+".mp3");
        var after = snapshot(); before.remove("ADMIN_AUDIT_LOGS"); after.remove("ADMIN_AUDIT_LOGS");
        assertThat(after).isEqualTo(before);
        if (completed) assertThat(jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,ticket)).isEqualTo(asset);
        verify(audioStorage,never()).deletePromoted(any());
    }

    @Test void activeTicketAndAuditRollbackPreventAnyRemoteDelete() throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        clearInvocations(audioStorage); var before = snapshot();
        assertThatThrownBy(() -> service.cleanup(actor,ticket)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        audioNow = NOW.plusSeconds(300);
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_audio_cleanup_audit_test CHECK (action <> 'AUDIO_STAGING_CLEANUP_REQUESTED')");
        try {
            assertThatThrownBy(() -> service.cleanup(actor,ticket)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_audio_cleanup_audit_test"); }
    }

    @Test void remoteFailureRetainsAuditedIntentAndCanBeRetriedWithoutChangingTicket() throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        audioNow = NOW.plusSeconds(300);
        doThrow(new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE)).when(audioStorage).deleteStaging(any());
        assertThatThrownBy(() -> service.cleanup(actor,ticket)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_STORAGE_UNAVAILABLE));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_STAGING_CLEANUP_REQUESTED'",Integer.class)).isEqualTo(1);
        doThrow(new AppException(ErrorCode.AUDIO_OBJECT_NOT_FOUND)).when(audioStorage).deleteStaging(any());
        service.cleanup(actor,ticket);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_STAGING_CLEANUP_REQUESTED'",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM audio_upload_tickets WHERE id=?",String.class,ticket)).isEqualTo("PENDING");
        verify(audioStorage,never()).deletePromoted(any());
    }

    @Test void maintenanceCanUseNewAdminFamilyButCurrentRevocationStillPreventsCleanup() throws Exception {
        var original = audioAdmin("owner"); UUID ticket = initiation.initiate(original,content.response,UUID.randomUUID()).ticketId();
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?",original.authSessionId());
        audioNow = NOW.plusSeconds(300); var maintainer = audioAdmin("maintainer");
        service.cleanup(maintainer,ticket); verify(audioStorage).deleteStaging(any());
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?",maintainer.authSessionId());
        var before = snapshot(); clearInvocations(audioStorage);
        assertThatThrownBy(() -> service.cleanup(maintainer,ticket)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void callerHeldTransactionIsRejectedBeforeAuditOrStorage() throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        audioNow = NOW.plusSeconds(300); var before = snapshot(); clearInvocations(audioStorage);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(tx -> {
            service.cleanup(actor,ticket); return null;
        })).isInstanceOf(IllegalTransactionStateException.class);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }
}

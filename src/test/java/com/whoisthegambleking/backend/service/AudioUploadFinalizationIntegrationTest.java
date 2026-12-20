package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.dto.response.AudioUploadAcceptanceResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.support.AudioAdministrationSupport;
import com.whoisthegambleking.backend.support.AudioPromotionFixtures;
import com.whoisthegambleking.backend.support.AudioUploadTicketFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.mp3;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AudioUploadFinalizationIntegrationTest extends AudioAdministrationSupport {
    @Autowired private AudioUploadFinalizationService service;
    @Autowired private AudioUploadInitiationService initiation;
    @Autowired private AudioUploadPolicyService policies;
    @Autowired private AdminBootstrapService bootstrap;
    private AudioUploadTicketFixtures content;
    private final Set<UUID> actors = new LinkedHashSet<>();
    private final Map<UUID,R2AudioStorage.PromotedAudio> remoteObjects = new ConcurrentHashMap<>();
    private AudioValidationService.ValidatedAudio decoded;
    private final Map<UUID,UUID> removedStaging = new ConcurrentHashMap<>();

    @BeforeEach void contentAndOfflineStorage() {
        content = new AudioUploadTicketFixtures(jdbc,NOW); content.seedV20();
        decoded = new AudioValidationService(properties()).validate(new ByteArrayInputStream(mp3()),20971520);
        when(audioStorage.presignUpload(any(),any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://upload.example.invalid/"+call.getArgument(0)),Map.of(),call.getArgument(1)));
        when(audioStorage.readAndValidate(any(),anyLong())).thenAnswer(call -> {
            assertNoTransaction(); return decoded;
        });
        when(audioStorage.promote(any(),any(),any())).thenAnswer(call -> promote(call.getArgument(0),call.getArgument(1)));
        doAnswer(call -> {
            assertNoTransaction(); R2AudioStorage.PromotedAudio owned = call.getArgument(0);
            assertThat(remoteObjects.remove(owned.identity().id())).isSameAs(owned);
            return null;
        }).when(audioStorage).deletePromoted(any());
        doAnswer(call -> {
            assertNoTransaction(); AudioUploadTicket ticket = call.getArgument(0);
            assertThat(ticket.getStagingKey()).isEqualTo("staging/"+ticket.getId()+".mp3");
            // JdbcTemplate obtains a separate connection: these rows must already be committed.
            UUID accepted = jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,ticket.getId());
            assertThat(accepted).isNotNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_asset_locations WHERE id=?",Integer.class,accepted)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED' AND target_id=?",Integer.class,accepted.toString())).isEqualTo(1);
            removedStaging.put(ticket.getId(),accepted); return null;
        }).when(audioStorage).deleteStaging(any());
    }

    private void assertNoTransaction() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(entities.isJoinedToTransaction()).isFalse();
    }

    private R2AudioStorage.PromotedAudio promote(AudioUploadTicket ticket, AudioAsset.Identity identity) {
        assertNoTransaction();
        var proof = AudioPromotionFixtures.promote(ticket,identity);
        assertThat(remoteObjects.putIfAbsent(identity.id(),proof)).isNull();
        return proof;
    }

    @AfterEach void ownedCleanup() {
        SecurityContextHolder.clearContext();
        for (UUID actor : actors) jdbc.update("DELETE FROM audio_upload_tickets WHERE uploaded_by_account_id=?",actor);
        for (UUID actor : actors) {
            jdbc.update("DELETE FROM audio_asset_locations WHERE id IN (SELECT id FROM audio_assets WHERE uploaded_by_account_id=?)",actor);
            jdbc.update("DELETE FROM audio_assets WHERE uploaded_by_account_id=?",actor);
            jdbc.update("DELETE FROM audio_upload_policies WHERE created_by_account_id=?",actor);
        }
        if (content != null) content.removeOwned();
    }

    private PlayerPrincipal admin() throws Exception {
        actors.add(bootstrap.bootstrap("root@audio-finalize.example.test",PASSWORD,"Administrator"));
        var login = mvc.perform(authPost("/api/auth/login",json.writeValueAsString(Map.of(
                "email","root@audio-finalize.example.test","password",PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        var authentication = new PlayerPrincipalConverter(audioClock).convert(decoder.decode(data(login).get("accessToken").asString()));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal) authentication.getPrincipal();
    }

    private UUID initiate(PlayerPrincipal actor) {
        UUID id = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        audioNow = NOW.plusSeconds(1); clearInvocations(audioStorage); return id;
    }

    private void removePolicy() {
        jdbc.update("DELETE FROM audio_assets WHERE id=?",content.legacyAsset);
        jdbc.update("DELETE FROM audio_upload_policies WHERE id=?",content.policy);
    }

    @Test void pipelineCommitsMeasuredReceiptThenReplayAfterExpirySkipsStorage() throws Exception {
        var actor = admin(); removePolicy(); var id = initiate(actor);
        var first = service.finalizeUpload(actor,id);
        assertThat(first.byteSize()).isEqualTo(decoded.byteSize());
        assertThat(first.durationMillis()).isEqualTo(decoded.durationMillis());
        assertThat(first.contentSha256()).isEqualTo(decoded.sha256());
        assertThat(first.createdAt()).isEqualTo(audioNow);
        assertThat(first.assetId().getMostSignificantBits() >>> 16).isEqualTo(audioNow.toEpochMilli());
        assertThat(first.replayed()).isFalse(); assertThat(remoteObjects).containsOnlyKeys(first.assetId());
        assertThat(jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,id)).isEqualTo(first.assetId());
        assertThat(jdbc.queryForObject("SELECT revision FROM audio_upload_policies",Long.class)).isZero();
        verify(audioStorage).readAndValidate(any(),eq(20971520L));
        verify(audioStorage,never()).deletePromoted(any()); verify(audioStorage).deleteStaging(any());
        assertThat(removedStaging).containsEntry(id,first.assetId());
        policies.change(actor,1L,0L); audioNow = NOW.plusSeconds(300);
        var before = snapshot(); clearInvocations(audioStorage);
        var replay = service.finalizeUpload(actor,id);
        assertThat(replay.assetId()).isEqualTo(first.assetId()); assertThat(replay.replayed()).isTrue();
        assertThat(replay.acceptedMaxBytes()).isEqualTo(first.acceptedMaxBytes());
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void failedPostCommitStagingDeletePreservesAssetReceiptAndStorageFreeReplay() throws Exception {
        var actor = admin(); var id = initiate(actor);
        doThrow(new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE)).when(audioStorage).deleteStaging(any());
        var accepted = service.finalizeUpload(actor,id);
        assertThat(accepted.replayed()).isFalse();
        assertThat(jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,id)).isEqualTo(accepted.assetId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_asset_locations WHERE id=?",Integer.class,accepted.assetId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'",Integer.class)).isEqualTo(1);
        assertThat(remoteObjects).containsOnlyKeys(accepted.assetId());
        assertThat(removedStaging).isEmpty(); verify(audioStorage,never()).deletePromoted(any());
        var before = snapshot(); clearInvocations(audioStorage);
        var replay = service.finalizeUpload(actor,id);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.assetId()).isEqualTo(accepted.assetId());
        assertThat(replay.acceptedAt()).isEqualTo(accepted.acceptedAt());
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void loweredCapDuringReadCanCommitWithoutWaitingAndRejectsAcceptanceWithOwnedCompensation() throws Exception {
        var actor = admin(); var id = initiate(actor);
        when(audioStorage.readAndValidate(any(),anyLong())).thenAnswer(call -> {
            assertNoTransaction(); policies.change(actor,1L,0L); return decoded;
        });
        assertError(actor,id,ErrorCode.AUDIO_FILE_TOO_LARGE);
        assertThat(remoteObjects).isEmpty();
        assertThat(jdbc.queryForObject("SELECT max_upload_bytes FROM audio_upload_policies",Long.class)).isEqualTo(1);
        assertPending(id,actor);
        verify(audioStorage).deletePromoted(any()); verify(audioStorage,never()).deleteStaging(any());
    }

    @Test void revokedOriginalFamilyDuringPromotionRejectsOldTokenAndCompensatesOnlyItsCandidate() throws Exception {
        var actor = admin(); var id = initiate(actor);
        doAnswer(call -> {
            var proof = promote(call.getArgument(0),call.getArgument(1));
            jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?",audioNow,actor.authSessionId());
            return proof;
        }).when(audioStorage).promote(any(),any(),any());
        assertError(actor,id,ErrorCode.FORBIDDEN);
        assertThat(remoteObjects).isEmpty(); assertPending(id,actor); verify(audioStorage).deletePromoted(any());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void realLateRollbackCompensatesAndRetryUsesNewIdentity(boolean absentPolicy) throws Exception {
        var actor = admin(); if (absentPolicy) removePolicy(); var id = initiate(actor);
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_audio_finalize_audit_test CHECK (action <> 'AUDIO_UPLOAD_FINALIZED')");
        try {
            assertThatThrownBy(() -> service.finalizeUpload(actor,id)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before); assertThat(remoteObjects).isEmpty();
            verify(audioStorage).deletePromoted(any());
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_audio_finalize_audit_test"); }
        clearInvocations(audioStorage);
        var accepted = service.finalizeUpload(actor,id);
        assertThat(accepted.replayed()).isFalse(); assertThat(remoteObjects).containsOnlyKeys(accepted.assetId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'",Integer.class)).isEqualTo(1);
        verify(audioStorage,never()).deletePromoted(any()); verify(audioStorage).deleteStaging(any());
        assertThat(removedStaging).containsEntry(id,accepted.assetId());
    }

    @Test void ambiguousPutLeavesObjectForDeferredReconciliationAndDoesNotWriteSql() throws Exception {
        var actor = admin(); var id = initiate(actor); var before = snapshot();
        doAnswer(call -> {
            promote(call.getArgument(0),call.getArgument(1));
            throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        }).when(audioStorage).promote(any(),any(),any());
        assertError(actor,id,ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        assertThat(remoteObjects).hasSize(1); assertThat(snapshot()).isEqualTo(before);
        verify(audioStorage,never()).deletePromoted(any()); verify(audioStorage,never()).deleteStaging(any());
    }

    @Test void errorAfterActualCommitRetainsWinnerAndRetryReplaysWithoutAnotherPut() throws Exception {
        var actor = admin(); var id = initiate(actor);
        var manager = (ConfigurableTransactionManager) transactions;
        var original = new java.util.ArrayList<>(manager.getTransactionExecutionListeners());
        var listeners = new java.util.ArrayList<>(original);
        var lostResponse = new IllegalStateException("fixture response lost after commit");
        listeners.add(new TransactionExecutionListener() {
            @Override public void afterCommit(TransactionExecution transaction, Throwable failure) {
                if ((AudioUploadAcceptanceService.class.getName()+".accept").equals(transaction.getTransactionName())) {
                    assertThat(failure).isNull(); throw lostResponse;
                }
            }
        });
        manager.setTransactionExecutionListeners(listeners);
        try {
            assertThatThrownBy(() -> service.finalizeUpload(actor,id)).isSameAs(lostResponse);
        } finally { manager.setTransactionExecutionListeners(original); }
        UUID winner = jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,id);
        assertThat(winner).isNotNull(); assertThat(remoteObjects).containsOnlyKeys(winner);
        verify(audioStorage,never()).deletePromoted(any());
        clearInvocations(audioStorage); var before = snapshot();
        var replay = service.finalizeUpload(actor,id);
        assertThat(replay.assetId()).isEqualTo(winner); assertThat(replay.replayed()).isTrue();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void callerTransactionIsRejectedBeforeAnyRemoteIo() throws Exception {
        var actor = admin(); var id = initiate(actor); var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(tx -> service.finalizeUpload(actor,id)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void anonymousPlayerAndPersistedDemotionCannotReadOrPromote() throws Exception {
        var actor = admin(); var id = initiate(actor);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.finalizeUpload(actor,id)).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor,null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        assertThatThrownBy(() -> service.finalizeUpload(actor,id)).isInstanceOf(AccessDeniedException.class);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?",actor.accountId()); var before = snapshot();
        assertError(actor,id,ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void simultaneousFinalizersReachRemoteIoWithoutLocksThenCommitOneWinnerAndDeleteOnlyLoser() throws Exception {
        var actor = admin(); var id = initiate(actor); var authentication = SecurityContextHolder.getContext().getAuthentication();
        var arrived = new CountDownLatch(2); var executor = Executors.newFixedThreadPool(2);
        doAnswer(call -> {
            var proof = promote(call.getArgument(0),call.getArgument(1));
            arrived.countDown(); assertThat(arrived.await(5,TimeUnit.SECONDS)).isTrue(); return proof;
        }).when(audioStorage).promote(any(),any(),any());
        java.util.concurrent.Callable<AudioUploadAcceptanceResponse> finalize = () -> {
            SecurityContextHolder.getContext().setAuthentication(authentication);
            try { return service.finalizeUpload(actor,id); }
            finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var first = executor.submit(finalize); var second = executor.submit(finalize);
            var a = first.get(10,TimeUnit.SECONDS); var b = second.get(10,TimeUnit.SECONDS);
            assertThat(a.assetId()).isEqualTo(b.assetId()); assertThat(a.replayed()).isNotEqualTo(b.replayed());
            assertThat(remoteObjects).containsOnlyKeys(a.assetId());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE uploaded_by_account_id=?",Integer.class,actor.accountId())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'",Integer.class)).isEqualTo(1);
            verify(audioStorage).deletePromoted(any());
            assertThat(removedStaging).containsOnlyKeys(id);
            assertThat(removedStaging.get(id)).isEqualTo(a.assetId());
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
    }

    private void assertPending(UUID id, PlayerPrincipal actor) {
        assertThat(jdbc.queryForObject("SELECT status FROM audio_upload_tickets WHERE id=?",String.class,id)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE uploaded_by_account_id=?",Integer.class,actor.accountId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'",Integer.class)).isZero();
    }

    private void assertError(PlayerPrincipal actor, UUID id, ErrorCode code) {
        assertThatThrownBy(() -> service.finalizeUpload(actor,id)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}

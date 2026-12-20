package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

class AudioFinalizationConcurrencyIntegrationTest extends AudioFlowSupport {
    @Autowired private AudioUploadPolicyService policies;

    @Test void policyCommittedAfterValidationIsRefreshedAfterAcceptanceWaitAndOnlyCandidateIsRemoved() throws Exception {
        var owner = audioAdmin("owner"); var ownerAuthentication = SecurityContextHolder.getContext().getAuthentication();
        UUID ticket = initiation.initiate(owner,content.response,UUID.randomUUID()).ticketId();
        audioNow = audioNow.plusSeconds(1);
        var editor = audioAdmin("editor");
        var validated = new CountDownLatch(1); var continueRead = new CountDownLatch(1);
        var removed = new AtomicReference<R2AudioStorage.PromotedAudio>();
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            validated.countDown(); assertThat(continueRead.await(5,TimeUnit.SECONDS)).isTrue(); return audio;
        }).when(audioStorage).readAndValidate(any(),anyLong());
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            removed.set(call.getArgument(0)); return null;
        }).when(audioStorage).deletePromoted(any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(ownerAuthentication);
                try { return finalization.finalizeUpload(owner,ticket); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(validated.await(5,TimeUnit.SECONDS)).isTrue();
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                policies.change(editor,1L,0L);
                continueRead.countDown();
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",Integer.class)).isGreaterThanOrEqualTo(1));
                assertThat(pending.isDone()).isFalse();
            });
            try { pending.get(5,TimeUnit.SECONDS); throw new AssertionError("Acceptance must use the committed smaller cap"); }
            catch (java.util.concurrent.ExecutionException failure) {
                assertThat(failure.getCause()).isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_FILE_TOO_LARGE));
            }
            assertThat(removed.get()).isNotNull(); assertThat(removed.get().ticketId()).isEqualTo(ticket);
            assertThat(jdbc.queryForObject("SELECT max_upload_bytes FROM audio_upload_policies",Long.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT status FROM audio_upload_tickets WHERE id=?",String.class,ticket)).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE uploaded_by_account_id=?",Integer.class,owner.accountId())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'",Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE id=?",Integer.class,content.legacyAsset)).isEqualTo(1);
        } finally {
            continueRead.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }
}

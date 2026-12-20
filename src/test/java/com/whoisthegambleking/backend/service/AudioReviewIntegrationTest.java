package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import com.whoisthegambleking.backend.support.AudioStorageFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;

class AudioReviewIntegrationTest extends AudioFlowSupport {
    @Autowired private AudioReviewService review;
    @Autowired private AdvisorContentService text;
    @Autowired private AdvisorResponseRepository responses;

    @Test void approvalReplacementReselectionAndDisablePreserveHistoryAndTextOnlyFallback() throws Exception {
        var actor=audioAdmin("root"); UUID first=acceptedAsset(actor),second=acceptedAsset(actor);
        text.approve(actor,content.response,0L); clearInvocations(audioStorage);
        var approved=review.approve(actor,first,0L,0L);
        assertThat(approved.asset().revision()).isEqualTo(1); assertThat(approved.publication().revision()).isEqualTo(1);
        assertThat(approved.publication().assetId()).isEqualTo(first); assertThat(approved.publication().eligible()).isTrue();
        var history=jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?",first);
        var replacement=review.approve(actor,second,0L,1L);
        assertThat(replacement.publication().assetId()).isEqualTo(second); assertThat(replacement.publication().revision()).isEqualTo(2);
        assertThat(jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?",first)).isEqualTo(history);
        var reselected=review.approve(actor,first,1L,2L);
        assertThat(reselected.asset().approvedAt()).isEqualTo(approved.asset().approvedAt());
        assertThat(reselected.asset().revision()).isEqualTo(1); assertThat(reselected.publication().revision()).isEqualTo(3);
        var before=snapshot(); audioNow=audioNow.plusSeconds(1);
        assertThat(review.approve(actor,first,1L,3L)).isEqualTo(reselected); assertThat(snapshot()).isEqualTo(before);
        var disabled=review.disable(actor,first,1L,3L);
        assertThat(disabled.asset().status()).isEqualTo(AudioAssetStatus.DISABLED);
        assertThat(disabled.asset().approvedAt()).isEqualTo(approved.asset().approvedAt());
        assertThat(disabled.publication().assetId()).isNull(); assertThat(disabled.publication().revision()).isEqualTo(4);
        assertThat(review.current(actor,content.response).eligible()).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM audio_assets WHERE id=?",String.class,second)).isEqualTo("APPROVED");
        UUID version=jdbc.queryForObject("SELECT question_version_id FROM advisor_responses WHERE id=?",UUID.class,content.response);
        var availableText=new TransactionTemplate(transactions).execute(tx -> responses.findEligible(version,AdvisorResponseRole.PHONE_A_FRIEND,"B",PageRequest.of(0,10))
                .stream().map(com.whoisthegambleking.backend.entity.AdvisorResponse::getId).toList());
        assertThat(availableText).contains(content.response);
        before=snapshot(); review.disable(actor,first,2L,4L); assertThat(snapshot()).isEqualTo(before);
        verifyNoInteractions(audioStorage);
    }

    @Test void draftTextAndUnknownLocationCannotApproveOrSeedSelection() throws Exception {
        var actor=audioAdmin("root"); var asset=acceptedAsset(actor); var before=snapshot(); clearInvocations(audioStorage);
        assertError(() -> review.approve(actor,asset,0L,0L),ErrorCode.AUDIO_APPROVAL_REQUIRES_CONTENT);
        assertThat(snapshot()).isEqualTo(before);
        text.approve(actor,content.response,0L); before=snapshot();
        assertError(() -> review.approve(actor,content.legacyAsset,0L,0L),ErrorCode.AUDIO_LOCATION_UNAVAILABLE);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void lateAuditFailureRollsBackApprovalAndFirstOrExistingSelection(boolean replacing) throws Exception {
        var actor=audioAdmin("root"); var first=acceptedAsset(actor); var next=acceptedAsset(actor);
        text.approve(actor,content.response,0L);
        if (replacing) review.approve(actor,first,0L,0L);
        var before=snapshot(); clearInvocations(audioStorage);
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_audio_review_audit_test CHECK (action <> 'AUDIO_PUBLISHED' OR target_id <> '"+next+"')");
        try {
            assertThatThrownBy(() -> review.approve(actor,next,0L,replacing ? 1L : 0L)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_audio_review_audit_test"); }
    }

    @ParameterizedTest @ValueSource(strings={"no-selection","advisor-off","text-disabled","asset-disabled","location-missing","location-foreign","future"})
    void actualEligibilityQueryNeverFallsBackToAnotherApprovedAssetOrExposesInvalidState(String scenario) throws Exception {
        var actor=audioAdmin("root"); text.approve(actor,content.response,0L);
        content.location(content.legacyAsset);
        jdbc.update("UPDATE audio_asset_locations SET endpoint=? WHERE id=?",AudioStorageFixtures.ENDPOINT,content.legacyAsset);
        audioNow=NOW.plusSeconds(10);
        if (!scenario.equals("no-selection")) review.approve(actor,content.legacyAsset,0L,0L);
        else jdbc.update("UPDATE audio_assets SET status='APPROVED',approved_by_account_id=?,approved_at=?,updated_at=? WHERE id=?",
                actor.accountId(),audioNow,audioNow,content.legacyAsset);
        switch(scenario) {
            case "advisor-off" -> jdbc.update("UPDATE advisors SET enabled=FALSE WHERE id=(SELECT advisor_id FROM advisor_responses WHERE id=?)",content.response);
            case "text-disabled" -> jdbc.update("UPDATE advisor_responses SET status='DISABLED' WHERE id=?",content.response);
            case "asset-disabled" -> jdbc.update("UPDATE audio_assets SET status='DISABLED' WHERE id=?",content.legacyAsset);
            case "location-missing" -> jdbc.update("DELETE FROM audio_asset_locations WHERE id=?",content.legacyAsset);
            case "location-foreign" -> jdbc.update("UPDATE audio_asset_locations SET bucket='foreign-bucket' WHERE id=?",content.legacyAsset);
            case "future" -> audioNow=NOW.plusSeconds(5);
            default -> { }
        }
        var before=snapshot(); clearInvocations(audioStorage);
        var current=review.current(actor,content.response);
        assertThat(current.eligible()).isFalse();
        if (scenario.equals("no-selection")) { assertThat(current.assetId()).isNull(); assertThat(current.revision()).isZero(); }
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void concurrentAdminsWithSamePublicationRevisionCannotOverwriteTheWinner() throws Exception {
        var owner=audioAdmin("owner"); var ownerAuthentication=SecurityContextHolder.getContext().getAuthentication();
        var first=acceptedAsset(owner); var second=acceptedAsset(owner); text.approve(owner,content.response,0L);
        var contender=audioAdmin("contender"); var contenderAuthentication=SecurityContextHolder.getContext().getAuthentication();
        SecurityContextHolder.getContext().setAuthentication(ownerAuthentication);
        var executor=Executors.newSingleThreadExecutor();
        try {
            var pending=new TransactionTemplate(transactions).execute(tx -> {
                var winner=review.approve(owner,first,0L,0L);
                assertThat(winner.publication().revision()).isEqualTo(1);
                var future=executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(contenderAuthentication);
                    try { return review.approve(contender,second,0L,0L); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",Integer.class)).isGreaterThanOrEqualTo(1));
                assertThat(future.isDone()).isFalse(); return future;
            });
            try { pending.get(5,TimeUnit.SECONDS); throw new AssertionError("Stale publication must be rejected"); }
            catch (java.util.concurrent.ExecutionException failure) {
                assertThat(failure.getCause()).isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION));
            }
            assertThat(review.current(owner,content.response).assetId()).isEqualTo(first);
            assertThat(jdbc.queryForObject("SELECT status FROM audio_assets WHERE id=?",String.class,second)).isEqualTo("DRAFT");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_APPROVED'",Integer.class)).isEqualTo(1);
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void textDisableCommittedDuringReviewWaitCannotPublishUsingStaleApproval() throws Exception {
        var moderator=audioAdmin("moderator"); var moderatorAuthentication=SecurityContextHolder.getContext().getAuthentication();
        var asset=acceptedAsset(moderator); text.approve(moderator,content.response,0L);
        var reviewer=audioAdmin("reviewer"); var reviewerAuthentication=SecurityContextHolder.getContext().getAuthentication();
        SecurityContextHolder.getContext().setAuthentication(moderatorAuthentication); clearInvocations(audioStorage);
        var executor=Executors.newSingleThreadExecutor();
        try {
            var pending=new TransactionTemplate(transactions).execute(tx -> {
                text.disable(moderator,content.response,1L);
                var future=executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(reviewerAuthentication);
                    try { return review.approve(reviewer,asset,0L,0L); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",Integer.class)).isGreaterThanOrEqualTo(1));
                assertThat(future.isDone()).isFalse(); return future;
            });
            try { pending.get(5,TimeUnit.SECONDS); throw new AssertionError("Disabled text cannot publish audio"); }
            catch (java.util.concurrent.ExecutionException failure) {
                assertThat(failure.getCause()).isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_APPROVAL_REQUIRES_CONTENT));
            }
            assertThat(jdbc.queryForObject("SELECT status FROM audio_assets WHERE id=?",String.class,asset)).isEqualTo("DRAFT");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_publications WHERE id=?",Integer.class,content.response)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_APPROVED'",Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT status FROM advisor_responses WHERE id=?",String.class,content.response)).isEqualTo("DISABLED");
            verifyNoInteractions(audioStorage);
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
    }

    private void assertError(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AppException.class,error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}

package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.response.AudioUploadAcceptanceResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.repository.AudioUploadTicketRepository;
import com.whoisthegambleking.backend.support.AudioAdministrationSupport;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.whoisthegambleking.backend.support.AudioPromotionFixtures.promote;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AudioUploadAcceptanceIntegrationTest extends AudioAdministrationSupport {
    @Autowired private AudioUploadAcceptanceService service;
    @Autowired private AudioUploadInitiationService initiation;
    @Autowired private AudioUploadPolicyService policies;
    @Autowired private AudioUploadTicketRepository tickets;
    @Autowired private AdminBootstrapService bootstrap;
    private AudioUploadTicketFixtures content;
    private final Set<UUID> actors = new LinkedHashSet<>();

    @BeforeEach void contentAndSigning() {
        content = new AudioUploadTicketFixtures(jdbc,NOW); content.seedV20();
        when(audioStorage.presignUpload(any(),any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://upload.example.invalid/" + call.getArgument(0)),Map.of(),call.getArgument(1)));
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

    private PlayerPrincipal admin(String name) throws Exception {
        actors.add(bootstrap.bootstrap(name + "@audio-accept.example.test",PASSWORD,"Administrator"));
        var login = mvc.perform(authPost("/api/auth/login",json.writeValueAsString(Map.of(
                "email",name + "@audio-accept.example.test","password",PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        var authentication = new PlayerPrincipalConverter(audioClock).convert(decoder.decode(data(login).get("accessToken").asString()));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal) authentication.getPrincipal();
    }

    private void removePolicy() {
        jdbc.update("DELETE FROM audio_assets WHERE id=?",content.legacyAsset);
        jdbc.update("DELETE FROM audio_upload_policies WHERE id=?",content.policy);
    }

    private R2AudioStorage.PromotedAudio promotion(PlayerPrincipal actor) {
        UUID ticketId = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        return promotionFor(ticketId);
    }

    private R2AudioStorage.PromotedAudio promotionFor(UUID ticketId) {
        var ticket = new TransactionTemplate(transactions).execute(tx -> {
            var found = tickets.lockCurrent(ticketId).orElseThrow();
            // Explicitly load the scalar relation bindings before leaving the transaction.
            found.getUploadedByAccount().getId(); found.getAuthSession().getId(); found.getAdvisorResponse().getId();
            return found;
        });
        audioNow = audioNow.plusSeconds(1);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var result = promote(ticket,AudioAsset.newIdentity(audioNow));
        audioNow = audioNow.plusSeconds(1);
        clearInvocations(audioStorage);
        return result;
    }

    @Test void commitsDefaultPolicyAssetLocationTicketAndAuditThenReplaysImmutableAcceptance() throws Exception {
        var actor = admin("root"); removePolicy(); var proof = promotion(actor);
        var accepted = service.accept(actor,proof.ticketId(),proof);
        assertThat(accepted.assetId()).isEqualTo(proof.identity().id());
        assertThat(accepted.assetId().version()).isEqualTo(7);
        assertThat(accepted.assetId().getMostSignificantBits() >>> 16).isEqualTo(proof.identity().createdAt().toEpochMilli());
        assertThat(accepted.createdAt()).isEqualTo(proof.identity().createdAt());
        assertThat(accepted.acceptedAt()).isEqualTo(audioNow);
        assertThat(accepted.byteSize()).isEqualTo(proof.byteSize());
        assertThat(accepted.durationMillis()).isEqualTo(proof.durationMillis());
        assertThat(accepted.contentSha256()).isEqualTo(proof.sha256());
        assertThat(accepted.acceptedMaxBytes()).isEqualTo(20971520);
        assertThat(accepted.status()).isEqualTo(AudioAssetStatus.DRAFT);
        assertThat(accepted.replayed()).isFalse();
        var asset = jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?",accepted.assetId());
        assertThat(asset.get("STORAGE_KEY")).isEqualTo(proof.key());
        assertThat(asset.get("ADVISOR_RESPONSE_ID")).isEqualTo(content.response);
        assertThat(asset.get("UPLOADED_BY_ACCOUNT_ID")).isEqualTo(actor.accountId());
        assertThat(asset.get("APPROVED_AT")).isNull(); assertThat(asset.get("APPROVED_BY_ACCOUNT_ID")).isNull();
        var policy = jdbc.queryForMap("SELECT * FROM audio_upload_policies");
        assertThat(policy.get("MAX_UPLOAD_BYTES")).isEqualTo(20971520L);
        assertThat(policy.get("REVISION")).isEqualTo(0L);
        var location = jdbc.queryForMap("SELECT * FROM audio_asset_locations WHERE id=?",accepted.assetId());
        assertThat(location.get("ENDPOINT")).isEqualTo(proof.endpoint()); assertThat(location.get("BUCKET")).isEqualTo(proof.bucket());
        var ticket = jdbc.queryForMap("SELECT * FROM audio_upload_tickets WHERE id=?",proof.ticketId());
        assertThat(ticket.get("STATUS")).isEqualTo("COMPLETED"); assertThat(ticket.get("REVISION")).isEqualTo(1L);
        assertThat(ticket.get("COMPLETED_ASSET_ID")).isEqualTo(accepted.assetId());
        var audit = jdbc.queryForMap("SELECT * FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'");
        assertThat(audit.get("ACTOR_ID")).isEqualTo(actor.playerId().toString());
        assertThat(audit.get("TARGET_ID")).isEqualTo(accepted.assetId().toString());
        assertThat(((OffsetDateTime)audit.get("CREATED_AT")).toInstant()).isEqualTo(audioNow);
        var before = snapshot();
        var replay = service.accept(actor,proof.ticketId(),null);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.assetId()).isEqualTo(accepted.assetId());
        assertThat(snapshot()).isEqualTo(before);
        policies.change(actor,1L,0L);
        jdbc.update("UPDATE audio_assets SET status='DISABLED' WHERE id=?",accepted.assetId());
        audioNow = NOW.plusSeconds(300); before = snapshot();
        replay = service.accept(actor,proof.ticketId(),null);
        assertThat(replay.status()).isEqualTo(AudioAssetStatus.DRAFT);
        assertThat(replay.acceptedMaxBytes()).isEqualTo(accepted.acceptedMaxBytes());
        assertThat(replay.acceptedAt()).isEqualTo(accepted.acceptedAt());
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void currentCapAfterPromotionRejectsOversizeWithoutChangingRows() throws Exception {
        var actor = admin("root"); var proof = promotion(actor);
        policies.change(actor,1L,0L); var before = snapshot();
        assertError(actor,proof,ErrorCode.AUDIO_FILE_TOO_LARGE);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void exactMeasuredCapAcceptsAndPersistsItsSnapshot() throws Exception {
        var actor = admin("root"); var proof = promotion(actor);
        policies.change(actor,proof.byteSize(),0L);
        var result = service.accept(actor,proof.ticketId(),proof);
        assertThat(result.acceptedMaxBytes()).isEqualTo(proof.byteSize());
        assertThat(jdbc.queryForObject("SELECT accepted_max_bytes FROM audio_assets WHERE id=?",Long.class,result.assetId()))
                .isEqualTo(proof.byteSize());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void lateAuditFailureRollsBackEveryAcceptanceWriteIncludingNewDefaultPolicy(boolean absentPolicy) throws Exception {
        var actor = admin("root"); if (absentPolicy) removePolicy(); var proof = promotion(actor);
        var before = snapshot(); var history = content.history();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_audio_accept_audit_test CHECK (action <> 'AUDIO_UPLOAD_FINALIZED')");
        try {
            assertThatThrownBy(() -> service.accept(actor,proof.ticketId(),proof)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before); assertThat(content.history()).isEqualTo(history);
            verifyNoInteractions(audioStorage);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_audio_accept_audit_test"); }
    }

    @Test void exactExpiryDoesNotSeedPolicyOrAcceptAsset() throws Exception {
        var actor = admin("root"); removePolicy(); var proof = promotion(actor);
        audioNow = NOW.plusSeconds(300); var before = snapshot();
        assertError(actor,proof,ErrorCode.AUDIO_UPLOAD_EXPIRED);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"other-account","new-family"})
    void originalOwnerAndOriginalFamilyRequired(String scenario) throws Exception {
        var actor = admin("root"); var proof = promotion(actor);
        var other = admin(scenario.equals("new-family") ? "root" : "other");
        var before = snapshot(); assertError(other,proof,ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void methodSecurityRejectsAnonymousAndPlayerAuthority() throws Exception {
        var actor = admin("root"); var proof = promotion(actor); var before = snapshot();
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.accept(actor,proof.ticketId(),proof)).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor,null,List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        assertThatThrownBy(() -> service.accept(actor,proof.ticketId(),proof)).isInstanceOf(AccessDeniedException.class);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"locked","demoted","revoked"})
    void persistedAdminEligibilityOverridesOldToken(String scenario) throws Exception {
        var actor = admin("root"); var proof = promotion(actor);
        switch(scenario) {
            case "locked" -> jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?",actor.accountId());
            case "demoted" -> jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?",actor.accountId());
            case "revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?",actor.authSessionId());
            default -> throw new AssertionError(scenario);
        }
        var before = snapshot(); assertError(actor,proof,ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void concurrentCandidatesCommitOneAssetAndAuditThenReturnWinner() throws Exception {
        var actor = admin("root"); var authentication = SecurityContextHolder.getContext().getAuthentication();
        var firstProof = promotion(actor); var secondProof = promotionFor(firstProof.ticketId());
        var executor = Executors.newSingleThreadExecutor();
        var pending = new AtomicReference<Future<AudioUploadAcceptanceResponse>>();
        try {
            var first = new TransactionTemplate(transactions).execute(tx -> {
                var result = service.accept(actor,firstProof.ticketId(),firstProof);
                pending.set(executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    try { return service.accept(actor,secondProof.ticketId(),secondProof); }
                    finally { SecurityContextHolder.clearContext(); }
                }));
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",Integer.class)).isGreaterThanOrEqualTo(1));
                assertThat(pending.get().isDone()).isFalse();
                return result;
            });
            var replay = pending.get().get(5,TimeUnit.SECONDS);
            assertThat(first.replayed()).isFalse(); assertThat(replay.replayed()).isTrue();
            assertThat(replay.assetId()).isEqualTo(firstProof.identity().id());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE uploaded_by_account_id=?",Integer.class,actor.accountId())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE id=?",Integer.class,secondProof.identity().id())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_FINALIZED'",Integer.class)).isEqualTo(1);
            verifyNoInteractions(audioStorage);
        } finally {
            executor.shutdownNow(); assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }

    private void assertError(PlayerPrincipal actor, R2AudioStorage.PromotedAudio proof, ErrorCode code) {
        assertThatThrownBy(() -> service.accept(actor,proof.ticketId(),proof)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}

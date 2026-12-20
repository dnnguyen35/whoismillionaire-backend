package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.response.AudioUploadTicketResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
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
import java.util.concurrent.TimeUnit;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AudioUploadInitiationIntegrationTest extends AudioAdministrationSupport {
    @Autowired private AudioUploadInitiationService service;
    @Autowired private AudioUploadTicketRepository tickets;
    @Autowired private AudioAssetRepository assets;
    @Autowired private AudioAssetLocationRepository locations;
    @Autowired private AdminBootstrapService bootstrap;
    private AudioUploadTicketFixtures content;
    private final Set<UUID> actors=new LinkedHashSet<>();

    @BeforeEach void contentAndLocalSigning() {
        content=new AudioUploadTicketFixtures(jdbc,NOW); content.seedV20();
        when(audioStorage.presignUpload(any(),any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://upload.example.invalid/"+call.getArgument(0)+"?signature=public-fixture"),
                Map.of("content-type",List.of("audio/mpeg"),"if-none-match",List.of("*")),call.getArgument(1)));
    }

    @AfterEach void ownedCleanup() {
        SecurityContextHolder.clearContext();
        for (UUID actor : actors) jdbc.update("DELETE FROM audio_upload_tickets WHERE uploaded_by_account_id=?",actor);
        if (content != null) {
            // Finalized test fixtures below are owned by these actors; remove only those exact rows.
            for (UUID actor : actors) {
                jdbc.update("DELETE FROM audio_asset_locations WHERE id IN (SELECT id FROM audio_assets WHERE uploaded_by_account_id=?)",actor);
                jdbc.update("DELETE FROM audio_assets WHERE uploaded_by_account_id=?",actor);
            }
            content.removeOwned();
        }
    }

    private PlayerPrincipal admin(String name) throws Exception {
        actors.add(bootstrap.bootstrap(name+"@audio-init.example.test",PASSWORD,"Administrator"));
        var login=mvc.perform(authPost("/api/auth/login",json.writeValueAsString(Map.of("email",name+"@audio-init.example.test","password",PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        var authentication=new PlayerPrincipalConverter(audioClock).convert(decoder.decode(data(login).get("accessToken").asString()));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal)authentication.getPrincipal();
    }

    @Test void committedInitiationAndReplayPreserveHistoryWithoutCreatingPolicyOrAssetsOrPersistingUrls() throws Exception {
        var actor=admin("root"); UUID request=UUID.randomUUID();
        jdbc.update("DELETE FROM audio_assets WHERE id=?",content.legacyAsset);
        jdbc.update("DELETE FROM audio_upload_policies WHERE id=?",content.policy);
        var before=snapshot(); var history=content.history();
        var first=service.initiate(actor,content.response,request);
        assertThat(first.ticketId().version()).isEqualTo(7);
        assertThat(first.ticketId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(first.advisorResponseId()).isEqualTo(content.response);
        assertThat(first.requestId()).isEqualTo(request);
        assertThat(first.createdAt()).isEqualTo(NOW);
        assertThat(first.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(first.status()).isEqualTo(AudioUploadTicketStatus.PENDING);
        assertThat(first.replayed()).isFalse();
        assertThat(first.completedAssetId()).isNull();
        assertThat(first.upload().url().getHost()).isEqualTo("upload.example.invalid");
        var row=jdbc.queryForMap("SELECT * FROM audio_upload_tickets WHERE id=?",first.ticketId());
        assertThat(row.get("UPLOADED_BY_ACCOUNT_ID")).isEqualTo(actor.accountId());
        assertThat(row.get("AUTH_SESSION_ID")).isEqualTo(actor.authSessionId());
        assertThat(row.get("ADVISOR_RESPONSE_ID")).isEqualTo(content.response);
        assertThat(row.get("REVISION")).isEqualTo(0L);
        assertThat(row.values().toString()).doesNotContain("signature=","upload.example.invalid");
        var committed=snapshot();
        audioNow=NOW.plusSeconds(30);
        var replay=service.initiate(actor,content.response,request);
        assertThat(replay.ticketId()).isEqualTo(first.ticketId());
        assertThat(replay.createdAt()).isEqualTo(first.createdAt());
        assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
        assertThat(replay.replayed()).isTrue();
        assertThat(snapshot()).isEqualTo(committed);
        var audits=jdbc.queryForList("SELECT * FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_INITIATED'");
        assertThat(audits).hasSize(1);
        assertThat(audits.getFirst().get("ACTOR_ID")).isEqualTo(actor.playerId().toString());
        assertThat(audits.getFirst().get("TARGET_ID")).isEqualTo(first.ticketId().toString());
        assertThat(audits.getFirst().get("SUMMARY")).isEqualTo("Created audio upload ticket");
        assertThat(((OffsetDateTime)audits.getFirst().get("CREATED_AT")).toInstant()).isEqualTo(NOW);
        assertThat(content.history()).isEqualTo(history);
        var after=snapshot();
        for (String table : List.of("AUDIO_UPLOAD_TICKETS","ADMIN_AUDIT_LOGS")) { before.remove(table); after.remove(table); }
        assertThat(after).isEqualTo(before);
    }

    @Test void payloadConflictDoesNotSignAndRequestNamespaceBelongsToEachAccount() throws Exception {
        var first=admin("root"); var auth=SecurityContextHolder.getContext().getAuthentication();
        UUID request=UUID.randomUUID(); var result=service.initiate(first,content.response,request);
        clearInvocations(audioStorage); var before=snapshot();
        assertThatThrownBy(() -> service.initiate(first,content.otherResponse,request)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        var second=admin("other");
        var separate=service.initiate(second,content.otherResponse,request);
        assertThat(separate.ticketId()).isNotEqualTo(result.ticketId());
        assertThat(separate.replayed()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_upload_tickets",Integer.class)).isEqualTo(2);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test void originalFamilyIsRequiredEvenForSameAccountAfterAnotherLogin() throws Exception {
        var first=admin("root"); UUID request=UUID.randomUUID(); service.initiate(first,content.response,request);
        var next=admin("root"); assertThat(next.authSessionId()).isNotEqualTo(first.authSessionId());
        clearInvocations(audioStorage); var before=snapshot();
        assertThatThrownBy(() -> service.initiate(next,content.response,request)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void exactExpiryRejectsPendingReplayWithoutSigningOrChangingRows() throws Exception {
        var actor=admin("root"); UUID request=UUID.randomUUID(); var result=service.initiate(actor,content.response,request);
        audioNow=result.expiresAt(); var before=snapshot(); clearInvocations(audioStorage);
        assertThatThrownBy(() -> service.initiate(actor,content.response,request)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_UPLOAD_EXPIRED));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void completedFixtureReplaysOriginalAssetAfterExpiryWithoutIssuingAnotherPut() throws Exception {
        var actor=admin("root"); UUID request=UUID.randomUUID(); var result=service.initiate(actor,content.response,request);
        // Persistence fixture only: F30.6.1 does not implement actual finalization/approval.
        UUID assetId=new TransactionTemplate(transactions).execute(tx -> {
            var asset=assets.saveAndFlush(new AudioAsset(entities.getReference(AdvisorResponse.class,content.response),
                    entities.getReference(AudioUploadPolicy.class,content.policy),1024,20971520,79,"a".repeat(64),
                    entities.getReference(Account.class,actor.accountId()),audioNow));
            var location=locations.saveAndFlush(new AudioAssetLocation(asset,ENDPOINT,BUCKET));
            tickets.lockCurrent(result.ticketId()).orElseThrow().complete(location,audioNow);
            return asset.getId();
        });
        audioNow=result.expiresAt(); var before=snapshot(); clearInvocations(audioStorage);
        var replay=service.initiate(actor,content.response,request);
        assertThat(replay.completedAssetId()).isEqualTo(assetId);
        assertThat(replay.status()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
        assertThat(replay.upload()).isNull(); assertThat(replay.replayed()).isTrue();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"sign","audit"})
    void signingOrLateAuditFailureRollsBackNewTicketAndDoesNotExposeAResponse(String boundary) throws Exception {
        var actor=admin("root"); var before=snapshot(); var history=content.history();
        if (boundary.equals("sign")) when(audioStorage.presignUpload(any(),any())).thenThrow(new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE));
        else jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_audio_init_audit_test CHECK (action <> 'AUDIO_UPLOAD_INITIATED')");
        try {
            var call=(org.assertj.core.api.ThrowableAssert.ThrowingCallable)() -> service.initiate(actor,content.response,UUID.randomUUID());
            if (boundary.equals("sign")) assertThatThrownBy(call).isInstanceOfSatisfying(AppException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_STORAGE_UNAVAILABLE));
            else assertThatThrownBy(call).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
            assertThat(content.history()).isEqualTo(history);
        } finally { if (boundary.equals("audit")) jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_audio_init_audit_test"); }
    }

    @Test void methodSecurityRejectsAnonymousAndPlayerAuthority() throws Exception {
        var actor=admin("root"); var before=snapshot();
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> service.initiate(actor,content.response,UUID.randomUUID())).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor,null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        assertThatThrownBy(() -> service.initiate(actor,content.response,UUID.randomUUID())).isInstanceOf(AccessDeniedException.class);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"locked","demoted","revoked"})
    void persistedAdminStateRejectsOldTokenBeforeCreatingAnything(String scenario) throws Exception {
        var actor=admin("root");
        switch(scenario) {
            case "locked" -> jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?",actor.accountId());
            case "demoted" -> jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?",actor.accountId());
            case "revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?",actor.authSessionId());
            default -> throw new AssertionError(scenario);
        }
        var before=snapshot();
        assertThatThrownBy(() -> service.initiate(actor,content.response,UUID.randomUUID())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void concurrentSameOwnerRequestCreatesOneTicketAndOneAuditThenReplays() throws Exception {
        var actor=admin("root"); var authentication=SecurityContextHolder.getContext().getAuthentication();
        UUID request=UUID.randomUUID(); var executor=Executors.newSingleThreadExecutor();
        var pending=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<AudioUploadTicketResponse>>();
        try {
            var first=new TransactionTemplate(transactions).execute(tx -> {
                var result=service.initiate(actor,content.response,request);
                pending.set(executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    try { return service.initiate(actor,content.response,request); }
                    finally { SecurityContextHolder.clearContext(); }
                }));
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL",Integer.class)).isGreaterThanOrEqualTo(1));
                assertThat(pending.get().isDone()).isFalse();
                return result;
            });
            var replay=pending.get().get(5,TimeUnit.SECONDS);
            assertThat(replay.ticketId()).isEqualTo(first.ticketId());
            assertThat(replay.replayed()).isTrue(); assertThat(first.replayed()).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_upload_tickets",Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_INITIATED'",Integer.class)).isEqualTo(1);
        } finally {
            executor.shutdownNow(); assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }
}

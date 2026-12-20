package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioUploadInitiationServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AdvisorResponseRepository responses;
    @Mock private AudioUploadTicketRepository tickets;
    @Mock private AdminAuditLogRepository audits;
    @Mock private ObjectProvider<R2AudioStorage> provider;
    @Mock private R2AudioStorage storage;
    @Mock private Clock clock;
    private java.time.Instant currentTime=NOW;
    private final AudioUploadTicketMapper mapper=Mappers.getMapper(AudioUploadTicketMapper.class);
    private final Account actor=new Account("admin@example.test","fixture-hash",AccountRole.ADMIN,NOW.minusSeconds(60));
    private final Player player=new Player("Administrator",AvatarCode.AVATAR_01,NOW.minusSeconds(60));
    private final AuthSession family=new AuthSession(player,PrincipalType.ACCOUNT,NOW.minusSeconds(60),NOW.plusSeconds(600));
    private final UUID responseId=UuidCreator.getTimeOrderedEpoch(NOW);
    private final UUID requestId=UUID.randomUUID();
    private final AdvisorResponse response=mock(AdvisorResponse.class);
    private final R2AudioStorage.SignedRequest signed=new R2AudioStorage.SignedRequest(URI.create("https://upload.example.invalid/?signature=private-fixture"),
            Map.of("content-type",List.of("audio/mpeg"),"if-none-match",List.of("*")),NOW.plusSeconds(300));

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,actor.getId(),family.getId(),AccountRole.ADMIN);
    }
    private AudioUploadInitiationService service() {
        return new AudioUploadInitiationService(identities,sessions,responses,tickets,audits,provider,properties(),mapper,clock);
    }
    @BeforeEach void freshAdmin() {
        player.linkAccount(actor,NOW.minusSeconds(60));
        lenient().when(clock.instant()).thenAnswer(call -> currentTime);
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.of(family));
        lenient().when(provider.getIfAvailable()).thenReturn(storage);
        lenient().when(response.getId()).thenReturn(responseId);
        lenient().when(responses.findById(responseId)).thenReturn(Optional.of(response));
        lenient().when(tickets.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(storage.presignUpload(any(),any())).thenReturn(signed);
    }

    @Test void createsClockTicketAndAtomicSafeAuditWithRedactedImmutableSigningDto() {
        var result=service().initiate(principal(),responseId,requestId);
        assertThat(result.ticketId().version()).isEqualTo(7);
        assertThat(result.ticketId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(result.advisorResponseId()).isEqualTo(responseId);
        assertThat(result.requestId()).isEqualTo(requestId);
        assertThat(result.createdAt()).isEqualTo(NOW);
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(result.status()).isEqualTo(AudioUploadTicketStatus.PENDING);
        assertThat(result.replayed()).isFalse();
        assertThat(result.completedAssetId()).isNull();
        assertThat(result.upload().url()).isEqualTo(signed.url());
        assertThat(result.upload().headers()).isEqualTo(signed.headers());
        assertThat(result.toString()).doesNotContain("signature","private-fixture");
        assertThat(result.upload().toString()).doesNotContain("signature","private-fixture");
        assertThatThrownBy(() -> result.upload().headers().put("other",List.of("x"))).isInstanceOf(UnsupportedOperationException.class);
        var created=ArgumentCaptor.forClass(AudioUploadTicket.class); verify(tickets).saveAndFlush(created.capture());
        assertThat(created.getValue().getUploadedByAccount()).isSameAs(actor);
        assertThat(created.getValue().getAuthSession()).isSameAs(family);
        assertThat(created.getValue().getEndpoint()).isEqualTo(ENDPOINT);
        assertThat(created.getValue().getBucket()).isEqualTo(BUCKET);
        assertThat(created.getValue().getStagingKey()).isEqualTo("staging/"+result.ticketId()+".mp3");
        var audit=ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(audit.capture());
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"actorId")).isEqualTo(player.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"targetId")).isEqualTo(result.ticketId().toString());
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"action")).isEqualTo("AUDIO_UPLOAD_INITIATED");
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"summary")).isEqualTo("Created audio upload ticket");
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"createdAt")).isEqualTo(NOW);
    }

    @Test void expiryIsCappedByCurrentFamilyRatherThanExtended() {
        ReflectionTestUtils.setField(family,"expiresAt",NOW.plusSeconds(30));
        var result=service().initiate(principal(),responseId,requestId);
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(30));
        verify(storage).presignUpload(result.ticketId(),NOW.plusSeconds(30));
    }

    @Test void pendingReplayReusesSavedIdentityAndExpiryWithoutAuditOrNewTicket() {
        var old=existing(NOW.minusSeconds(10),NOW.plusSeconds(20));
        var result=service().initiate(principal(),responseId,requestId);
        assertThat(result.ticketId()).isEqualTo(old.getId());
        assertThat(result.replayed()).isTrue();
        assertThat(result.createdAt()).isEqualTo(NOW.minusSeconds(10));
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(20));
        verify(storage).presignUpload(old.getId(),old.getExpiresAt());
        verify(tickets,never()).saveAndFlush(any()); verifyNoInteractions(audits,responses);
    }

    @Test void completedReplayReturnsOriginalAssetWithoutSigningEvenWhenExpiredOrR2Disabled() {
        var old=existing(NOW.minusSeconds(60),NOW.minusSeconds(1));
        var asset=new AudioAsset(response,mock(AudioUploadPolicy.class),1,20,1,"a".repeat(64),actor,NOW.minusSeconds(30));
        ReflectionTestUtils.setField(old,"status",AudioUploadTicketStatus.COMPLETED);
        ReflectionTestUtils.setField(old,"completedAsset",asset);
        var result=service().initiate(principal(),responseId,requestId);
        assertThat(result.completedAssetId()).isEqualTo(asset.getId());
        assertThat(result.status()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
        assertThat(result.upload()).isNull(); assertThat(result.replayed()).isTrue();
        verifyNoInteractions(provider,storage,audits,responses);
    }

    @ParameterizedTest @ValueSource(strings={"payload","owner","family","expired","backwards","location","disappeared"})
    void rejectedReplayCannotCreateOrSignAnything(String scenario) {
        var old=existing(scenario.equals("backwards") ? NOW.plusSeconds(1) : NOW.minusSeconds(10),
                scenario.equals("expired") ? NOW : NOW.plusSeconds(60));
        UUID requested=responseId;
        switch (scenario) {
            case "payload" -> requested=UUID.randomUUID();
            case "owner" -> ReflectionTestUtils.setField(old,"uploadedByAccount",new Account("other@example.test","hash",AccountRole.ADMIN,NOW));
            case "family" -> ReflectionTestUtils.setField(old,"authSession",new AuthSession(player,PrincipalType.ACCOUNT,NOW,NOW.plusSeconds(60)));
            case "location" -> ReflectionTestUtils.setField(old,"bucket","foreign-bucket");
            case "disappeared" -> when(tickets.lockCurrent(old.getId())).thenReturn(Optional.empty());
            default -> { }
        }
        var input=requested;
        var error=catchThrowableOfType(AppException.class,() -> service().initiate(principal(),input,requestId));
        var code=switch(scenario) {
            case "payload" -> ErrorCode.REQUEST_ID_CONFLICT;
            case "owner","family" -> ErrorCode.FORBIDDEN;
            case "expired" -> ErrorCode.AUDIO_UPLOAD_EXPIRED;
            case "backwards" -> ErrorCode.CONCURRENT_MODIFICATION;
            case "disappeared" -> ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND;
            default -> ErrorCode.AUDIO_UPLOAD_CONFLICT;
        };
        assertThat(error.getErrorCode()).isEqualTo(code);
        verifyNoInteractions(storage,audits,responses); verify(tickets,never()).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(strings={"null-response","null-request","disabled","missing-response","short-family","sign-failure","expired-during-sign","family-expired-during-sign"})
    void invalidNewUploadNeverAppendsAnAudit(String scenario) {
        switch(scenario) {
            case "disabled" -> when(provider.getIfAvailable()).thenReturn(null);
            case "missing-response" -> when(responses.findById(responseId)).thenReturn(Optional.empty());
            case "short-family" -> ReflectionTestUtils.setField(family,"expiresAt",NOW.plusMillis(500));
            case "sign-failure" -> when(storage.presignUpload(any(),any())).thenThrow(new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE));
            case "expired-during-sign" -> when(storage.presignUpload(any(),any())).thenAnswer(call -> {
                currentTime=NOW.plusSeconds(300); return signed;
            });
            case "family-expired-during-sign" -> when(storage.presignUpload(any(),any())).thenAnswer(call -> {
                currentTime=NOW.plusSeconds(600); return signed;
            });
            default -> { }
        }
        var error=catchThrowableOfType(AppException.class,() -> service().initiate(principal(),
                scenario.equals("null-response") ? null : responseId,scenario.equals("null-request") ? null : requestId));
        var code=switch(scenario) {
            case "null-response","null-request" -> ErrorCode.INVALID_REQUEST;
            case "missing-response" -> ErrorCode.ADVISOR_CONTENT_NOT_FOUND;
            case "short-family","expired-during-sign" -> ErrorCode.AUDIO_UPLOAD_EXPIRED;
            case "family-expired-during-sign" -> ErrorCode.FORBIDDEN;
            default -> ErrorCode.AUDIO_STORAGE_UNAVAILABLE;
        };
        assertThat(error.getErrorCode()).isEqualTo(code); verifyNoInteractions(audits);
    }

    @ParameterizedTest @ValueSource(strings={"23505","23503"})
    void uniqueInsertConflictIsSafeButOtherIntegrityFailuresPropagate(String state) {
        var failure=new DataIntegrityViolationException("fixture",new SQLException("fixture",state));
        when(tickets.saveAndFlush(any())).thenThrow(failure);
        if (state.equals("23505")) {
            var error=catchThrowableOfType(AppException.class,() -> service().initiate(principal(),responseId,requestId));
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
        } else assertThatThrownBy(() -> service().initiate(principal(),responseId,requestId)).isSameAs(failure);
        verifyNoInteractions(storage,audits);
    }

    @ParameterizedTest @ValueSource(strings={"anonymous","guest","missing-player","unlinked","wrong-account","missing-account","locked","demoted","foreign-family","missing-family","guest-family","revoked","expired"})
    void freshAdminEligibilityPrecedesTicketReplayAndSigning(String scenario) {
        var principal=principal();
        switch(scenario) {
            case "anonymous" -> principal=null;
            case "guest" -> principal=new PlayerPrincipal(player.getId(),PrincipalType.GUEST,null,family.getId(),AccountRole.PLAYER);
            case "missing-player" -> when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.empty());
            case "unlinked" -> ReflectionTestUtils.setField(player,"account",null);
            case "wrong-account" -> principal=new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,UUID.randomUUID(),family.getId(),AccountRole.ADMIN);
            case "missing-account" -> when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.empty());
            case "locked" -> actor.changeStatus(AccountStatus.LOCKED,NOW);
            case "demoted" -> ReflectionTestUtils.setField(actor,"role",AccountRole.PLAYER);
            case "foreign-family" -> when(sessions.findFamilyIds(player.getId())).thenReturn(List.of());
            case "missing-family" -> when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.empty());
            case "guest-family" -> ReflectionTestUtils.setField(family,"principalType",PrincipalType.GUEST);
            case "revoked" -> family.revoke(NOW);
            case "expired" -> ReflectionTestUtils.setField(family,"expiresAt",NOW);
            default -> throw new AssertionError(scenario);
        }
        var input=principal;
        var error=catchThrowableOfType(AppException.class,() -> service().initiate(input,responseId,requestId));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(tickets,responses,storage,audits,provider);
    }

    private AudioUploadTicket existing(java.time.Instant created,java.time.Instant expires) {
        var ticket=new AudioUploadTicket(actor,family,response,requestId,ENDPOINT,BUCKET,created,expires);
        when(tickets.findByUploaderAndRequestId(actor.getId(),requestId)).thenReturn(Optional.of(ticket));
        when(tickets.lockCurrent(ticket.getId())).thenReturn(Optional.of(ticket));
        return ticket;
    }
}

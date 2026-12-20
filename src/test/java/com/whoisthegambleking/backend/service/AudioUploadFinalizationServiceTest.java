package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudioUploadAcceptanceMapper;
import com.whoisthegambleking.backend.service.AudioUploadAcceptanceService.AcceptanceAttempt;
import com.whoisthegambleking.backend.service.AudioUploadAcceptanceService.Preparation;
import com.whoisthegambleking.backend.support.AudioPromotionFixtures;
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
import org.springframework.transaction.support.TransactionSynchronization;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.mp3;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioUploadFinalizationServiceTest {
    @Mock private AudioUploadAcceptanceService acceptance;
    @Mock private ObjectProvider<R2AudioStorage> provider;
    @Mock private R2AudioStorage storage;
    private final Clock clock = Clock.fixed(NOW,java.time.ZoneOffset.UTC);
    private final Account actor = new Account("admin@example.test","fixture-hash",AccountRole.ADMIN,NOW.minusSeconds(60));
    private final Player player = new Player("Administrator",AvatarCode.AVATAR_01,NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player,PrincipalType.ACCOUNT,NOW.minusSeconds(60),NOW.plusSeconds(600));
    private final AdvisorResponse response = mock(AdvisorResponse.class);
    private final AudioUploadAcceptanceMapper mapper = Mappers.getMapper(AudioUploadAcceptanceMapper.class);
    private AudioUploadTicket ticket;
    private AudioValidationService.ValidatedAudio audio;
    private AudioUploadFinalizationService service;
    private PlayerPrincipal principal;

    @BeforeEach void fixture() {
        player.linkAccount(actor,NOW.minusSeconds(60));
        principal = new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,actor.getId(),family.getId(),AccountRole.ADMIN);
        lenient().when(response.getId()).thenReturn(UUID.randomUUID());
        ticket = new AudioUploadTicket(actor,family,response,UUID.randomUUID(),ENDPOINT,BUCKET,NOW.minusSeconds(10),NOW.plusSeconds(300));
        audio = new AudioValidationService(properties()).validate(new ByteArrayInputStream(mp3()),20971520);
        service = new AudioUploadFinalizationService(acceptance,provider,clock);
        lenient().when(acceptance.prepare(principal,ticket.getId())).thenReturn(new Preparation(ticket,1251,null));
        lenient().when(provider.getIfAvailable()).thenReturn(storage);
        lenient().when(storage.readAndValidate(ticket,1251)).thenReturn(audio);
        lenient().when(storage.promote(eq(ticket),any(),eq(audio))).thenAnswer(call ->
                AudioPromotionFixtures.promote(ticket,call.getArgument(1)));
        lenient().when(acceptance.accept(eq(principal),eq(ticket.getId()),any(),any())).thenAnswer(call -> {
            R2AudioStorage.PromotedAudio proof = call.getArgument(2);
            complete(proof.identity());
            AcceptanceAttempt attempt = call.getArgument(3); attempt.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            return mapper.toResponse(ticket,false);
        });
    }

    private void complete(AudioAsset.Identity identity) {
        var asset = new AudioAsset(identity,response,new AudioUploadPolicy(20971520,actor,NOW.minusSeconds(10)),
                audio.byteSize(),1251,audio.durationMillis(),audio.sha256(),actor);
        ticket.complete(new AudioAssetLocation(asset,ENDPOINT,BUCKET),NOW);
    }

    @Test void finalizesExactDecodedBytesUsingClockIdentityAndReturnsAcceptance() {
        var result = service.finalizeUpload(principal,ticket.getId());
        assertThat(result.ticketId()).isEqualTo(ticket.getId());
        assertThat(result.byteSize()).isEqualTo(audio.byteSize());
        assertThat(result.durationMillis()).isEqualTo(audio.durationMillis());
        assertThat(result.contentSha256()).isEqualTo(audio.sha256());
        assertThat(result.createdAt()).isEqualTo(NOW);
        assertThat(result.assetId().version()).isEqualTo(7);
        assertThat(result.assetId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(result.replayed()).isFalse();
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
        verify(storage).readAndValidate(ticket,1251);
        verify(storage,never()).deletePromoted(any()); verify(storage).deleteStaging(ticket);
    }

    @Test void completedReplayAvoidsAllStorageEvenWhenDisabled() {
        complete(AudioAsset.newIdentity(NOW.minusSeconds(1)));
        var original = mapper.toResponse(ticket,true);
        when(acceptance.prepare(principal,ticket.getId())).thenReturn(new Preparation(null,0,original));
        assertThat(service.finalizeUpload(principal,ticket.getId())).isSameAs(original);
        verifyNoInteractions(provider,storage);
        verify(acceptance,never()).accept(any(),any(),any(),any());
    }

    @Test void preparationFailurePrecedesAnyStorageAccess() {
        var failure = new AppException(ErrorCode.FORBIDDEN);
        when(acceptance.prepare(principal,ticket.getId())).thenThrow(failure);
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isSameAs(failure);
        verifyNoInteractions(provider,storage);
    }

    @Test void unavailableStorageDoesNotAttemptAcceptance() {
        when(provider.getIfAvailable()).thenReturn(null);
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_STORAGE_UNAVAILABLE));
        verifyNoInteractions(storage); verify(acceptance,never()).accept(any(),any(),any(),any());
    }

    @Test void invalidReadDoesNotPromoteOrDeleteAnything() {
        var failure = new AppException(ErrorCode.INVALID_AUDIO);
        when(storage.readAndValidate(ticket,1251)).thenThrow(failure);
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isSameAs(failure);
        verify(storage,never()).promote(any(),any(),any()); verify(storage,never()).deletePromoted(any());
        verify(acceptance,never()).accept(any(),any(),any(),any());
    }

    @ParameterizedTest @ValueSource(strings={"collision","ambiguous-put"})
    void failedPromotionHasNoOwnedReceiptAndMustNotDelete(String scenario) {
        var failure = new AppException(scenario.equals("collision") ? ErrorCode.AUDIO_UPLOAD_CONFLICT : ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        when(storage.promote(any(),any(),any())).thenThrow(failure);
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isSameAs(failure);
        verify(storage,never()).deletePromoted(any()); verify(storage,never()).deleteStaging(any());
        verify(acceptance,never()).accept(any(),any(),any(),any());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void expiryOrBackwardClockAfterReadAvoidsAnUnnecessaryPut(boolean backwards) {
        Instant now = backwards ? ticket.getCreatedAt().minusNanos(1) : ticket.getExpiresAt();
        service = new AudioUploadFinalizationService(acceptance,provider,Clock.fixed(now,java.time.ZoneOffset.UTC));
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(backwards ? ErrorCode.CONCURRENT_MODIFICATION : ErrorCode.AUDIO_UPLOAD_EXPIRED));
        verify(storage,never()).promote(any(),any(),any()); verify(storage,never()).deletePromoted(any());
    }

    @ParameterizedTest @ValueSource(ints={-1,0,1,2})
    void onlyConfirmedRollbackPermitsFailureCompensation(int completion) {
        var failure = new AppException(ErrorCode.AUDIO_FILE_TOO_LARGE);
        when(acceptance.accept(eq(principal),eq(ticket.getId()),any(),any())).thenAnswer(call -> {
            AcceptanceAttempt attempt = call.getArgument(3);
            if (completion >= 0) attempt.afterCompletion(completion);
            throw failure;
        });
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isSameAs(failure);
        if (completion == TransactionSynchronization.STATUS_ROLLED_BACK) {
            var owned = ArgumentCaptor.forClass(R2AudioStorage.PromotedAudio.class); verify(storage).deletePromoted(owned.capture());
            assertThat(owned.getValue().ticketId()).isEqualTo(ticket.getId());
            assertThat(owned.getValue().sha256()).isEqualTo(audio.sha256());
        } else verify(storage,never()).deletePromoted(any());
        verify(storage,never()).deleteStaging(any());
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void returnedCompetingWinnerDeletesOnlyThisCandidateAndCleanupFailurePreservesReceipt(boolean cleanupFails) {
        var winner = AudioAsset.newIdentity(NOW.minusSeconds(1));
        when(acceptance.accept(eq(principal),eq(ticket.getId()),any(),any())).thenAnswer(call -> {
            complete(winner);
            AcceptanceAttempt attempt = call.getArgument(3); attempt.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            return mapper.toResponse(ticket,true);
        });
        if (cleanupFails) doThrow(new IllegalStateException("sensitive SDK fixture details")).when(storage).deletePromoted(any());
        var result = service.finalizeUpload(principal,ticket.getId());
        assertThat(result.assetId()).isEqualTo(winner.id()); assertThat(result.replayed()).isTrue();
        var owned = ArgumentCaptor.forClass(R2AudioStorage.PromotedAudio.class); verify(storage).deletePromoted(owned.capture());
        assertThat(owned.getValue().identity().id()).isNotEqualTo(winner.id());
        verify(storage).deleteStaging(ticket);
    }

    @ParameterizedTest @ValueSource(strings={"missing","unavailable","unexpected"})
    void stagingCleanupFailureCannotUndoCommittedAcceptanceOrDeleteAcceptedAsset(String scenario) {
        RuntimeException failure = switch(scenario) {
            case "missing" -> new AppException(ErrorCode.AUDIO_OBJECT_NOT_FOUND);
            case "unavailable" -> new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
            default -> new IllegalStateException("sensitive SDK fixture details");
        };
        doThrow(failure).when(storage).deleteStaging(ticket);
        var result = service.finalizeUpload(principal,ticket.getId());
        assertThat(result.assetId()).isEqualTo(ticket.getCompletedAsset().getId());
        assertThat(result.byteSize()).isEqualTo(audio.byteSize()); assertThat(result.replayed()).isFalse();
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
        assertThat(ticket.getCompletedAsset().getContentSha256()).isEqualTo(audio.sha256());
        verify(storage).deleteStaging(ticket); verify(storage,never()).deletePromoted(any());
    }

    @Test void returnedResultWithoutConfirmedCommitLeavesStagingForLifecycle() {
        when(acceptance.accept(eq(principal),eq(ticket.getId()),any(),any())).thenAnswer(call -> {
            R2AudioStorage.PromotedAudio proof = call.getArgument(2);
            complete(proof.identity()); // Simulate a result with no authoritative completion callback.
            return mapper.toResponse(ticket,false);
        });
        var result = service.finalizeUpload(principal,ticket.getId());
        assertThat(result.assetId()).isEqualTo(ticket.getCompletedAsset().getId());
        assertThat(result.replayed()).isFalse();
        verify(storage,never()).deleteStaging(any()); verify(storage,never()).deletePromoted(any());
    }

    @Test void failedCleanupAfterRollbackPreservesOriginalError() {
        var failure = new AppException(ErrorCode.AUDIO_UPLOAD_EXPIRED);
        when(acceptance.accept(eq(principal),eq(ticket.getId()),any(),any())).thenAnswer(call -> {
            AcceptanceAttempt attempt = call.getArgument(3); attempt.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            throw failure;
        });
        doThrow(new IllegalStateException("sensitive SDK fixture details")).when(storage).deletePromoted(any());
        assertThatThrownBy(() -> service.finalizeUpload(principal,ticket.getId())).isSameAs(failure);
        verify(storage).deletePromoted(any());
    }
}

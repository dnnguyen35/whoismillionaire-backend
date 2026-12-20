package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioStagingCleanupServiceTest {
    @Mock private AudioUploadAcceptanceService acceptance;
    @Mock private ObjectProvider<R2AudioStorage> provider;
    @Mock private R2AudioStorage storage;
    private final Account actor = new Account("admin@example.test","fixture",AccountRole.ADMIN,NOW.minusSeconds(60));
    private final Player player = new Player("Administrator",AvatarCode.AVATAR_01,NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player,PrincipalType.ACCOUNT,NOW.minusSeconds(60),NOW.plusSeconds(600));
    private AudioUploadTicket ticket;
    private PlayerPrincipal principal;
    private AudioStagingCleanupService service;

    @BeforeEach void fixture() {
        player.linkAccount(actor,NOW.minusSeconds(60));
        principal = new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,actor.getId(),family.getId(),AccountRole.ADMIN);
        ticket = new AudioUploadTicket(actor,family,mock(AdvisorResponse.class),UUID.randomUUID(),ENDPOINT,BUCKET,NOW.minusSeconds(60),NOW);
        lenient().when(acceptance.prepareStagingCleanup(principal,ticket.getId())).thenReturn(ticket);
        lenient().when(provider.getIfAvailable()).thenReturn(storage);
        service = new AudioStagingCleanupService(acceptance,provider,Clock.fixed(NOW,ZoneOffset.UTC));
    }

    @Test void removesOnlyExpiredStagingAndPreservesTicketBusinessState() {
        var exists = new AtomicBoolean(true);
        doAnswer(call -> {
            AudioUploadTicket selected = call.getArgument(0);
            assertThat(selected.getStagingKey()).isEqualTo("staging/"+ticket.getId()+".mp3");
            exists.set(false); return null;
        }).when(storage).deleteStaging(ticket);
        service.cleanup(principal,ticket.getId());
        assertThat(exists).isFalse(); assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
        assertThat(ticket.getCompletedAsset()).isNull(); verify(storage,never()).deletePromoted(any());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void missingObjectIsIdempotentButUnavailableStorageMustBeRetried(boolean missing) {
        var failure = new AppException(missing ? ErrorCode.AUDIO_OBJECT_NOT_FOUND : ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        doThrow(failure).when(storage).deleteStaging(ticket);
        if (missing) assertThatCode(() -> service.cleanup(principal,ticket.getId())).doesNotThrowAnyException();
        else assertThatThrownBy(() -> service.cleanup(principal,ticket.getId())).isSameAs(failure);
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
        verify(storage,never()).deletePromoted(any());
    }

    @Test void preparationFailureCannotReachStorage() {
        var failure = new AppException(ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED);
        when(acceptance.prepareStagingCleanup(principal,ticket.getId())).thenThrow(failure);
        assertThatThrownBy(() -> service.cleanup(principal,ticket.getId())).isSameAs(failure);
        verifyNoInteractions(provider,storage);
    }

    @Test void disabledStorageFailsWithoutDeletingAnything() {
        when(provider.getIfAvailable()).thenReturn(null);
        assertThatThrownBy(() -> service.cleanup(principal,ticket.getId())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_STORAGE_UNAVAILABLE));
        verifyNoInteractions(storage);
    }

    @Test void clockRollbackBetweenPreparationAndDeleteDoesNotRemoveActiveStaging() {
        service = new AudioStagingCleanupService(acceptance,provider,Clock.fixed(NOW.minusNanos(1),ZoneOffset.UTC));
        assertThatThrownBy(() -> service.cleanup(principal,ticket.getId())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED));
        verifyNoInteractions(storage);
    }
}

package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.service.AudioUploadFinalizationService;
import com.whoisthegambleking.backend.service.AudioUploadInitiationService;
import com.whoisthegambleking.backend.service.AudioValidationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Shared audio fixtures retain the same cached context; SDK/cloud calls remain mocked. */
public abstract class AudioFlowSupport extends AudioAdministrationSupport {
    @Autowired protected AudioUploadInitiationService initiation;
    @Autowired protected AudioUploadFinalizationService finalization;
    @Autowired protected AdminBootstrapService bootstrap;
    protected AudioUploadTicketFixtures content;
    protected final Set<UUID> audioActors = new LinkedHashSet<>();
    protected AudioValidationService.ValidatedAudio audio;
    protected String accessToken;

    @BeforeEach void audioContentAndBoundaries() {
        content = new AudioUploadTicketFixtures(jdbc,NOW); content.seedV20();
        audio = new AudioValidationService(AudioStorageFixtures.properties()).validate(new ByteArrayInputStream(AudioStorageFixtures.mp3()),20971520);
        when(audioStorage.presignUpload(any(),any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://upload.example.invalid/?signature=public-fixture"),
                Map.of("content-type",List.of("audio/mpeg"),"if-none-match",List.of("*")),call.getArgument(1)));
        when(audioStorage.readAndValidate(any(),anyLong())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse(); return audio;
        });
        when(audioStorage.promote(any(),any(),any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return AudioPromotionFixtures.promote(call.getArgument(0),call.getArgument(1));
        });
        when(audioStorage.presignPreview(any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://preview.example.invalid/?signature=public-preview"),Map.of(),audioNow.plusSeconds(60)));
    }

    protected PlayerPrincipal audioAdmin(String name) throws Exception {
        audioActors.add(bootstrap.bootstrap(name+"@audio-flow.example.test",PASSWORD,"Administrator"));
        var login = mvc.perform(authPost("/api/auth/login",json.writeValueAsString(Map.of(
                "email",name+"@audio-flow.example.test","password",PASSWORD)))).andExpect(status().isOk()).andReturn();
        accessToken = data(login).get("accessToken").asString();
        var authentication = new PlayerPrincipalConverter(audioClock).convert(decoder.decode(accessToken));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal)authentication.getPrincipal();
    }

    protected UUID acceptedAsset(PlayerPrincipal actor) {
        UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        audioNow = audioNow.plusSeconds(1);
        return finalization.finalizeUpload(actor,ticket).assetId();
    }

    @AfterEach void removeAudioOwnedRows() {
        SecurityContextHolder.clearContext();
        if (content != null) jdbc.update("DELETE FROM audio_publications WHERE id IN (?,?)",content.response,content.otherResponse);
        for (UUID actor : audioActors) jdbc.update("DELETE FROM audio_upload_tickets WHERE uploaded_by_account_id=?",actor);
        for (UUID actor : audioActors) {
            jdbc.update("DELETE FROM audio_asset_locations WHERE id IN (SELECT id FROM audio_assets WHERE uploaded_by_account_id=?)",actor);
            jdbc.update("DELETE FROM audio_assets WHERE uploaded_by_account_id=?",actor);
            jdbc.update("DELETE FROM audio_upload_policies WHERE created_by_account_id=?",actor);
        }
        if (content != null) content.removeOwned();
    }
}

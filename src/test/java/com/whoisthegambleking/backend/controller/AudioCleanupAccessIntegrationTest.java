package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.support.AudioFlowSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AudioCleanupAccessIntegrationTest extends AudioFlowSupport {
    private static final String API = "/api/admin/audio/upload-tickets/";

    @Test void cleanupHttpRequiresExpiryAndNeverDeletesAcceptedAssetAcrossRetries() throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        UUID asset = finalization.finalizeUpload(actor,ticket).assetId();
        var before = snapshot(); clearInvocations(audioStorage);
        mvc.perform(post(API+ticket+"/cleanup").header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("AUDIO_UPLOAD_NOT_EXPIRED"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        var calls = new AtomicInteger(); audioNow = NOW.plusSeconds(300);
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            com.whoisthegambleking.backend.entity.AudioUploadTicket selected = call.getArgument(0);
            assertThat(selected.getStagingKey()).isEqualTo("staging/"+ticket+".mp3"); calls.incrementAndGet(); return null;
        }).when(audioStorage).deleteStaging(any());
        for (int retry=0;retry<2;retry++) mvc.perform(post(API+ticket+"/cleanup").header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL,containsString("no-store")))
                .andExpect(jsonPath("$.error").doesNotExist());
        assertThat(calls).hasValue(2);
        assertThat(jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,ticket)).isEqualTo(asset);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_asset_locations WHERE id=?",Integer.class,asset)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='AUDIO_STAGING_CLEANUP_REQUESTED'",Integer.class)).isEqualTo(2);
    }

    @Test void cleanupRejectsClientChosenKeysAndUnknownTicketsBeforeRemoteIo() throws Exception {
        audioAdmin("root"); var before = snapshot(); clearInvocations(audioStorage);
        UUID id = UUID.randomUUID();
        mvc.perform(post(API+id+"/cleanup").header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"accepted-asset.mp3\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("INVALID_REQUEST"));
        mvc.perform(post(API+id+"/cleanup").queryParam("key","accepted-asset.mp3").header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("INVALID_FILTER"));
        mvc.perform(post(API+id+"/cleanup").header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.errorCode").value("AUDIO_UPLOAD_TICKET_NOT_FOUND"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }
}

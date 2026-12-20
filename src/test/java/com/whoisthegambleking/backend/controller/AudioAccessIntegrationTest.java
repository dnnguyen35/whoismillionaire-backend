package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed JWT -> actual controllers/services -> H2; only R2 boundary is mocked. */
class AudioAccessIntegrationTest extends AudioFlowSupport {
    private static final String API = "/api/admin/audio";
    private String authorization() { return "Bearer "+accessToken; }
    private String initiateBody(UUID requestId) throws Exception {
        return json.writeValueAsString(Map.of("advisorResponseId",content.response,"requestId",requestId));
    }
    private MockHttpServletRequestBuilder jsonRequest(MockHttpServletRequestBuilder request, String body) {
        return request.header(HttpHeaders.AUTHORIZATION,authorization()).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test void adminHttpFlowCreatesAndReplaysSafeReceiptsWithMetadataPolicyAndPrivatePreview() throws Exception {
        audioAdmin("root"); UUID request = UUID.randomUUID(); var history = content.history();
        var initiated = mvc.perform(jsonRequest(post(API+"/upload-tickets"),initiateBody(request)))
                .andExpect(status().isCreated()).andExpect(header().string(HttpHeaders.CACHE_CONTROL,containsString("no-store")))
                .andExpect(jsonPath("$.error").doesNotExist()).andExpect(jsonPath("$.data.status").value("PENDING")).andReturn();
        String ticket = data(initiated).get("ticketId").asString();
        assertThat(data(initiated).get("upload").get("url").asString()).startsWith("https://upload.example.invalid/");
        mvc.perform(jsonRequest(post(API+"/upload-tickets"),initiateBody(request))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketId").value(ticket)).andExpect(jsonPath("$.data.replayed").value(true));
        audioNow = audioNow.plusSeconds(1);
        var accepted = mvc.perform(jsonRequest(post(API+"/upload-tickets/"+ticket+"/finalize"),"{}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL,containsString("no-store"))).andReturn();
        String asset = data(accepted).get("assetId").asString();
        assertThat(data(accepted).get("byteSize").asLong()).isEqualTo(audio.byteSize());
        assertThat(data(accepted).get("contentSha256").asString()).isEqualTo(audio.sha256());
        verify(audioStorage).deleteStaging(any());
        String receipt = accepted.getResponse().getContentAsString();
        assertThat(receipt).doesNotContain("storageKey","bucket","endpoint","upload","correctAnswer","contentText","questionText");
        mvc.perform(get(API+"/assets/"+asset).header(HttpHeaders.AUTHORIZATION,authorization()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(asset))
                .andExpect(jsonPath("$.data.advisorResponseId").value(content.response.toString()));
        mvc.perform(get(API+"/assets").queryParam("advisorResponseId",content.response.toString()).header(HttpHeaders.AUTHORIZATION,authorization()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get(API+"/upload-policy").header(HttpHeaders.AUTHORIZATION,authorization()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.maxUploadBytes").value(20971520));
        mvc.perform(jsonRequest(put(API+"/upload-policy"),"{\"maxUploadBytes\":1,\"expectedRevision\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(jsonRequest(post(API+"/assets/"+asset+"/preview"),"{}"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL,containsString("no-store")))
                .andExpect(jsonPath("$.data.url").value("https://preview.example.invalid/?signature=public-preview"));
        var before = snapshot(); clearInvocations(audioStorage);
        audioNow = NOW.plusSeconds(300);
        mvc.perform(jsonRequest(post(API+"/upload-tickets/"+ticket+"/finalize"),"{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.assetId").value(asset))
                .andExpect(jsonPath("$.data.acceptedMaxBytes").value(20971520)).andExpect(jsonPath("$.data.replayed").value(true));
        var replay = mvc.perform(jsonRequest(post(API+"/upload-tickets"),initiateBody(request))).andExpect(status().isOk()).andReturn();
        assertThat(data(replay).get("upload").isNull()).isTrue();
        assertThat(snapshot()).isEqualTo(before); assertThat(content.history()).isEqualTo(history); verifyNoInteractions(audioStorage);
    }

    @Test void failedStagingDeleteStillReturnsCreatedAndReplayReturnsOriginalAsset() throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        doThrow(new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE)).when(audioStorage).deleteStaging(any());
        var created = mvc.perform(jsonRequest(post(API+"/upload-tickets/"+ticket+"/finalize"),"{}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.data.status").value("DRAFT")).andReturn();
        String asset = data(created).get("assetId").asString();
        assertThat(jdbc.queryForObject("SELECT completed_asset_id FROM audio_upload_tickets WHERE id=?",UUID.class,ticket))
                .isEqualTo(UUID.fromString(asset));
        verify(audioStorage).deleteStaging(any()); var before = snapshot(); clearInvocations(audioStorage);
        mvc.perform(jsonRequest(post(API+"/upload-tickets/"+ticket+"/finalize"),"{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.assetId").value(asset))
                .andExpect(jsonPath("$.data.replayed").value(true));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"anonymous","guest","player"})
    void everyAudioRouteRequiresAdminBearerAuthority(String kind) throws Exception {
        String token = switch(kind) { case "guest" -> bearer(guest()); case "player" -> bearer(register()); default -> null; };
        UUID id = UUID.randomUUID(); var before = snapshot(); clearInvocations(audioStorage);
        List<MockHttpServletRequestBuilder> routes = List.of(post(API+"/upload-tickets").content(initiateBody(id)),
                post(API+"/upload-tickets/"+id+"/finalize").content("{}"),post(API+"/upload-tickets/"+id+"/cleanup").content("{}"),get(API+"/assets/"+id),
                get(API+"/assets").queryParam("advisorResponseId",content.response.toString()),
                post(API+"/assets/"+id+"/preview").content("{}"),get(API+"/upload-policy"),
                put(API+"/upload-policy").content("{\"maxUploadBytes\":1,\"expectedRevision\":0}"));
        for (var route : routes) {
            if (token != null) route.header(HttpHeaders.AUTHORIZATION,token);
            mvc.perform(route.contentType(MediaType.APPLICATION_JSON)).andExpect(status().is(kind.equals("anonymous") ? 401 : 403));
        }
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"foreign-key","duplicate","trailing","missing","command-metadata","policy-string","policy-float"})
    void strictJsonRejectsUntrustedMetadataAndAmbiguousInputsBeforeAnyWrite(String scenario) throws Exception {
        audioAdmin("root"); String body = initiateBody(UUID.randomUUID()); String path = "/upload-tickets";
        MockHttpServletRequestBuilder request;
        switch(scenario) {
            case "foreign-key" -> body = body.substring(0,body.length()-1)+",\"storageKey\":\"foreign.mp3\"}";
            case "duplicate" -> body = body.substring(0,body.length()-1)+",\"requestId\":\""+UUID.randomUUID()+"\"}";
            case "trailing" -> body += " {}";
            case "missing" -> body = "{}";
            case "command-metadata" -> { path = "/upload-tickets/"+UUID.randomUUID()+"/finalize"; body = "{\"byteSize\":1}"; }
            case "policy-string" -> { path = "/upload-policy"; body = "{\"maxUploadBytes\":\"1\",\"expectedRevision\":0}"; }
            case "policy-float" -> { path = "/upload-policy"; body = "{\"maxUploadBytes\":1.5,\"expectedRevision\":0}"; }
            default -> throw new AssertionError(scenario);
        }
        request = path.equals("/upload-policy") ? put(API+path) : post(API+path);
        var before = snapshot(); clearInvocations(audioStorage);
        mvc.perform(jsonRequest(request,body)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.errorCode").value(scenario.equals("missing") ? "VALIDATION_ERROR" : "INVALID_REQUEST"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"unknown-query","duplicate-query","page","missing-asset","missing-response","legacy-preview","stale-policy"})
    void queryAndMainDomainErrorsPreserveHttpStatusAndSafeCode(String scenario) throws Exception {
        audioAdmin("root"); MockHttpServletRequestBuilder request;
        String code; int expected;
        switch(scenario) {
            case "unknown-query" -> { request = get(API+"/assets").queryParam("advisorResponseId",content.response.toString()).queryParam("sort","storageKey"); code="INVALID_FILTER"; expected=400; }
            case "duplicate-query" -> { request = get(API+"/assets").queryParam("advisorResponseId",content.response.toString()).queryParam("page","0","1"); code="INVALID_FILTER"; expected=400; }
            case "page" -> { request = get(API+"/assets").queryParam("advisorResponseId",content.response.toString()).queryParam("size","101"); code="INVALID_FILTER"; expected=400; }
            case "missing-asset" -> { request = get(API+"/assets/"+UUID.randomUUID()); code="AUDIO_ASSET_NOT_FOUND"; expected=404; }
            case "missing-response" -> { request = get(API+"/assets").queryParam("advisorResponseId",UUID.randomUUID().toString()); code="ADVISOR_CONTENT_NOT_FOUND"; expected=404; }
            case "legacy-preview" -> { request = post(API+"/assets/"+content.legacyAsset+"/preview").content("{}"); code="AUDIO_LOCATION_UNAVAILABLE"; expected=409; }
            default -> { request = put(API+"/upload-policy").content("{\"maxUploadBytes\":1,\"expectedRevision\":99}"); code="CONCURRENT_MODIFICATION"; expected=409; }
        }
        var before = snapshot(); clearInvocations(audioStorage);
        mvc.perform(request.header(HttpHeaders.AUTHORIZATION,authorization()).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().is(expected)).andExpect(jsonPath("$.error.errorCode").value(code));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void anotherAdminCannotFinalizeOwnersTicketAndOldLockedAdminCannotSign() throws Exception {
        var owner = audioAdmin("owner"); UUID ticket = initiation.initiate(owner,content.response,UUID.randomUUID()).ticketId();
        var other = audioAdmin("other"); var before = snapshot(); clearInvocations(audioStorage);
        mvc.perform(jsonRequest(post(API+"/upload-tickets/"+ticket+"/finalize"),"{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("FORBIDDEN"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?",other.accountId()); before = snapshot();
        mvc.perform(get(API+"/upload-policy").header(HttpHeaders.AUTHORIZATION,authorization()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("FORBIDDEN"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"invalid","oversize","unavailable"})
    void finalizationStorageErrorsKeepTheirDistinctHttpCodesWithoutAcceptingAnything(String scenario) throws Exception {
        var actor = audioAdmin("root"); UUID ticket = initiation.initiate(actor,content.response,UUID.randomUUID()).ticketId();
        ErrorCode error = switch(scenario) { case "invalid" -> ErrorCode.INVALID_AUDIO; case "oversize" -> ErrorCode.AUDIO_FILE_TOO_LARGE; default -> ErrorCode.AUDIO_STORAGE_UNAVAILABLE; };
        doThrow(new AppException(error)).when(audioStorage).readAndValidate(any(),anyLong()); var before = snapshot();
        mvc.perform(jsonRequest(post(API+"/upload-tickets/"+ticket+"/finalize"),"{}"))
                .andExpect(status().is(error.getStatus().value())).andExpect(jsonPath("$.error.errorCode").value(error.name()));
        assertThat(snapshot()).isEqualTo(before);
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.service.AdvisorContentService;
import com.whoisthegambleking.backend.service.AudioReviewService;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AudioReviewAccessIntegrationTest extends AudioFlowSupport {
    private static final String API="/api/admin/audio";
    @Autowired private AdvisorContentService text;
    @Autowired private AudioReviewService review;

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken).contentType(MediaType.APPLICATION_JSON);
    }
    private String revisions(long asset,long selection) {
        return "{\"expectedRevision\":"+asset+",\"expectedPublicationRevision\":"+selection+"}";
    }

    @Test void completeAdminReviewWorkflowPublishesOneSelectionAndPreservesSafeHistory() throws Exception {
        var actor=audioAdmin("root"); UUID first=acceptedAsset(actor),second=acceptedAsset(actor);
        mvc.perform(authorized(post("/api/admin/advisor-responses/"+content.response+"/approve")).content("{\"expectedRevision\":0}"))
                .andExpect(status().isOk()); clearInvocations(audioStorage);
        var approved=mvc.perform(authorized(post(API+"/assets/"+first+"/approve")).content(revisions(0,0)))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL,containsString("no-store")))
                .andExpect(jsonPath("$.data.asset.status").value("APPROVED")).andExpect(jsonPath("$.data.asset.revision").value(1))
                .andExpect(jsonPath("$.data.publication.revision").value(1)).andExpect(jsonPath("$.data.publication.assetId").value(first.toString()))
                .andExpect(jsonPath("$.data.publication.eligible").value(true)).andReturn();
        assertThat(approved.getResponse().getContentAsString()).doesNotContain("storageKey","bucket","endpoint","url","contentText","questionText","correctAnswer");
        mvc.perform(authorized(get(API+"/review-queue"))).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(authorized(get(API+"/review-queue")).queryParam("status","APPROVED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].id").value(first.toString()));
        mvc.perform(authorized(post(API+"/assets/"+second+"/approve")).content(revisions(0,1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.publication.assetId").value(second.toString()))
                .andExpect(jsonPath("$.data.publication.revision").value(2));
        mvc.perform(authorized(get(API+"/assets/"+first))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED")).andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(authorized(get(API+"/publications/"+content.response))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assetId").value(second.toString())).andExpect(jsonPath("$.data.eligible").value(true));
        mvc.perform(authorized(post(API+"/assets/"+first+"/disable")).content(revisions(1,2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.asset.status").value("DISABLED"))
                .andExpect(jsonPath("$.data.publication.assetId").value(second.toString())).andExpect(jsonPath("$.data.publication.revision").value(2));
        mvc.perform(authorized(post(API+"/assets/"+second+"/disable")).content(revisions(1,2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.asset.revision").value(2))
                .andExpect(jsonPath("$.data.publication.revision").value(3)).andExpect(jsonPath("$.data.publication.eligible").value(false));
        var current=mvc.perform(authorized(get(API+"/publications/"+content.response))).andExpect(status().isOk()).andReturn();
        assertThat(data(current).get("assetId").isNull()).isTrue();
        mvc.perform(authorized(post(API+"/assets/"+second+"/preview")).content("{}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("AUDIO_ASSET_STATE_CONFLICT"));
        var before=snapshot();
        mvc.perform(authorized(post(API+"/assets/"+second+"/disable")).content(revisions(2,3))).andExpect(status().isOk());
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void absentSelectionAndEmptyFilteredQueueAreSafeReadOnlyResults() throws Exception {
        audioAdmin("root"); var before=snapshot(); clearInvocations(audioStorage);
        var result=mvc.perform(authorized(get(API+"/publications/"+content.otherResponse))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(0)).andExpect(jsonPath("$.data.eligible").value(false)).andReturn();
        assertThat(data(result).get("assetId").isNull()).isTrue();
        mvc.perform(authorized(get(API+"/review-queue")).queryParam("advisorResponseId",content.otherResponse.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"anonymous","guest","player"})
    void allReviewRoutesRequireAdminBearerAuthority(String principal) throws Exception {
        String token=switch(principal) { case "guest" -> bearer(guest()); case "player" -> bearer(register()); default -> null; };
        UUID id=UUID.randomUUID(); var before=snapshot(); clearInvocations(audioStorage);
        List<MockHttpServletRequestBuilder> routes=List.of(post(API+"/assets/"+id+"/approve").content(revisions(0,0)),
                post(API+"/assets/"+id+"/disable").content(revisions(0,0)),get(API+"/publications/"+id),get(API+"/review-queue"));
        for (var route:routes) {
            if (token!=null) route.header(HttpHeaders.AUTHORIZATION,token);
            mvc.perform(route.contentType(MediaType.APPLICATION_JSON)).andExpect(status().is(principal.equals("anonymous") ? 401 : 403));
        }
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"text-draft","disabled","missing","stale-asset","stale-selection","legacy","bad-query","page","bad-status","missing-parent"})
    void mainStateRevisionAndQueryErrorsHaveStableHttpContracts(String scenario) throws Exception {
        var actor=audioAdmin("root"); UUID id=acceptedAsset(actor);
        if (!scenario.equals("text-draft")) text.approve(actor,content.response,0L);
        long assetRevision=0,pubRevision=0;
        if (scenario.equals("disabled")) { review.disable(actor,id,0L,0L); assetRevision=1; }
        if (scenario.equals("stale-asset")) assetRevision=1;
        if (scenario.equals("stale-selection")) pubRevision=1;
        if (scenario.equals("legacy")) id=content.legacyAsset;
        if (scenario.equals("missing")) id=UUID.randomUUID();
        var request=post(API+"/assets/"+id+"/approve").content(revisions(assetRevision,pubRevision));
        MockHttpServletRequestBuilder selected=request;
        if (scenario.equals("bad-query")) selected=get(API+"/review-queue").queryParam("sort","storageKey");
        if (scenario.equals("page")) selected=get(API+"/review-queue").queryParam("page","10001");
        if (scenario.equals("bad-status")) selected=get(API+"/review-queue").queryParam("status","ALL");
        if (scenario.equals("missing-parent")) selected=get(API+"/publications/"+UUID.randomUUID());
        String code=switch(scenario) {
            case "text-draft" -> "AUDIO_APPROVAL_REQUIRES_CONTENT";
            case "disabled" -> "AUDIO_REVIEW_STATE_CONFLICT";
            case "missing" -> "AUDIO_ASSET_NOT_FOUND";
            case "legacy" -> "AUDIO_LOCATION_UNAVAILABLE";
            case "bad-query","page" -> "INVALID_FILTER";
            case "bad-status" -> "INVALID_REQUEST";
            case "missing-parent" -> "ADVISOR_CONTENT_NOT_FOUND";
            default -> "CONCURRENT_MODIFICATION";
        };
        int expected=switch(scenario) { case "missing","missing-parent" -> 404; case "bad-query","page","bad-status" -> 400; default -> 409; };
        var before=snapshot(); clearInvocations(audioStorage);
        mvc.perform(authorized(selected)).andExpect(status().is(expected)).andExpect(jsonPath("$.error.errorCode").value(code));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(strings={"unknown","duplicate","trailing","float","string","missing-publication","negative"})
    void strictReviewJsonRejectsAmbiguousRevisionsAndClientChosenState(String scenario) throws Exception {
        audioAdmin("root"); String body=revisions(0,0);
        body=switch(scenario) {
            case "unknown" -> body.substring(0,body.length()-1)+",\"status\":\"APPROVED\"}";
            case "duplicate" -> body.substring(0,body.length()-1)+",\"expectedRevision\":0}";
            case "trailing" -> body+" {}";
            case "float" -> "{\"expectedRevision\":0.5,\"expectedPublicationRevision\":0}";
            case "string" -> "{\"expectedRevision\":\"0\",\"expectedPublicationRevision\":0}";
            case "missing-publication" -> "{\"expectedRevision\":0}";
            default -> revisions(0,-1);
        };
        var before=snapshot(); clearInvocations(audioStorage);
        mvc.perform(authorized(post(API+"/assets/"+content.legacyAsset+"/approve")).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value(
                        scenario.equals("missing-publication") || scenario.equals("negative") ? "VALIDATION_ERROR" : "INVALID_REQUEST"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void persistedAdminLockOverridesAnOldAdminJwt() throws Exception {
        var actor=audioAdmin("root"); jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?",actor.accountId());
        var before=snapshot(); clearInvocations(audioStorage);
        mvc.perform(authorized(get(API+"/review-queue"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("FORBIDDEN"));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }
}

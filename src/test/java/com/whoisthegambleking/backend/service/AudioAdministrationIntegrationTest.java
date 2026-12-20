package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.support.AudioFlowSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;

class AudioAdministrationIntegrationTest extends AudioFlowSupport {
    @Autowired private AudioAdministrationService service;

    @Test void reloadsMeasuredMetadataAndPagesExactHistoricalResponseWithoutChangingRows() throws Exception {
        var actor = audioAdmin("root"); var first = acceptedAsset(actor); var second = acceptedAsset(actor);
        var before = snapshot(); clearInvocations(audioStorage);
        var detail = service.get(actor,first);
        assertThat(detail.byteSize()).isEqualTo(audio.byteSize());
        assertThat(detail.contentSha256()).isEqualTo(audio.sha256());
        assertThat(detail.advisorResponseId()).isEqualTo(content.response);
        assertThat(service.list(actor,content.otherResponse,0,10).content()).isEmpty();
        var page = service.list(actor,content.response,0,1);
        assertThat(page.totalElements()).isEqualTo(3); // two new assets plus the preserved legacy v4 asset
        assertThat(page.content().getFirst().id()).isEqualTo(second);
        assertThat(service.list(actor,content.response,1,1).content().getFirst().id()).isEqualTo(first);
        assertThat(service.list(actor,content.response,2,1).content().getFirst().id()).isEqualTo(content.legacyAsset);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void signingIsPrivateAndReadOnlyWhileLegacyAndDisabledAssetsAreRejected() throws Exception {
        var actor = audioAdmin("root"); var asset = acceptedAsset(actor); var before = snapshot();
        var preview = service.preview(actor,asset);
        assertThat(preview.url().getHost()).isEqualTo("preview.example.invalid");
        assertThat(preview.expiresAt()).isEqualTo(audioNow.plusSeconds(60));
        assertThat(preview.toString()).doesNotContain("signature","public-preview");
        assertThat(snapshot()).isEqualTo(before);
        assertThatThrownBy(() -> service.preview(actor,content.legacyAsset)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_LOCATION_UNAVAILABLE));
        jdbc.update("UPDATE audio_assets SET status='DISABLED' WHERE id=?",asset);
        clearInvocations(audioStorage);
        assertThatThrownBy(() -> service.preview(actor,asset)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_ASSET_STATE_CONFLICT));
        verifyNoInteractions(audioStorage);
    }

    @Test void persistedLockOnOldAdminTokenPreventsSigning() throws Exception {
        var actor = audioAdmin("root"); var asset = acceptedAsset(actor);
        jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?",actor.accountId());
        var before = snapshot(); clearInvocations(audioStorage);
        assertThatThrownBy(() -> service.preview(actor,asset)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }
}

package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.service.AudioValidationService;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.ZoneOffset;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.mp3;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real decoder/adapter receipt, with only the remote PUT mocked; no cloud requests. */
public final class AudioPromotionFixtures {
    private AudioPromotionFixtures() {}

    public static R2AudioStorage.PromotedAudio promote(AudioUploadTicket ticket, AudioAsset.Identity identity) {
        var client = mock(S3Client.class);
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().eTag("public-fixture-etag").build());
        var validation = new AudioValidationService(properties());
        var audio = validation.validate(new ByteArrayInputStream(mp3()), properties().serverMaxBytes());
        return new R2AudioStorage(client, null, properties(), validation, Clock.fixed(identity.createdAt(), ZoneOffset.UTC))
                .promote(ticket, identity, audio);
    }
}

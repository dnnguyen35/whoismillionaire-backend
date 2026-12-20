package com.whoisthegambleking.backend.integration;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.AudioValidationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ACCESS;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.SECRET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.mp3;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.join;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;

class R2AudioStorageTest {
    private final S3Client client = mock(S3Client.class);
    private final AudioValidationService validation = new AudioValidationService(properties());
    private S3Presigner presigner;
    private R2AudioStorage storage;
    private AudioUploadTicket ticket;

    @BeforeEach void offlineClients() {
        presigner = S3Presigner.builder().endpointOverride(properties().endpointUri()).region(Region.of("auto"))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS, SECRET)))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build();
        storage = new R2AudioStorage(client, presigner, properties(), validation, Clock.fixed(NOW, ZoneOffset.UTC));
        ticket = new AudioUploadTicket(mock(Account.class), mock(AuthSession.class), mock(AdvisorResponse.class),
                UUID.randomUUID(), ENDPOINT, BUCKET, NOW, NOW.plusSeconds(60));
    }

    @AfterEach void close() { presigner.close(); }

    @Test void boundedPlaybackSignsOnlySavedLocationAndChecksActualSdkExpiry() throws Exception {
        var signer = mock(S3Presigner.class);
        var signed = mock(software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest.class);
        when(signed.url()).thenReturn(java.net.URI.create("https://audio.example.invalid/?signature=fixture").toURL());
        when(signed.signedHeaders()).thenReturn(java.util.Map.of());
        when(signed.expiration()).thenReturn(NOW.plusSeconds(29));
        when(signer.presignGetObject(any(software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest.class))).thenReturn(signed);
        var bounded = new R2AudioStorage(client, signer, properties(), validation, Clock.fixed(NOW, ZoneOffset.UTC));
        var asset = new AudioAsset(mock(AdvisorResponse.class), mock(AudioUploadPolicy.class), 1024, 20971520, 1000,
                "a".repeat(64), mock(Account.class), NOW);
        var location = new AudioAssetLocation(asset, ENDPOINT, BUCKET);
        var result = bounded.presignPlayback(location, NOW.plusSeconds(30));
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(29));
        var request = ArgumentCaptor.forClass(software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest.class);
        verify(signer).presignGetObject(request.capture());
        assertThat(request.getValue().signatureDuration()).isEqualTo(java.time.Duration.ofSeconds(29));
        assertThat(request.getValue().getObjectRequest().key()).isEqualTo(asset.getStorageKey());
        assertThat(request.getValue().getObjectRequest().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().getObjectRequest().responseCacheControl()).isEqualTo("private, no-store");
        assertThat(result.toString()).doesNotContain("signature=fixture");
        when(signed.expiration()).thenReturn(NOW.plusSeconds(31));
        assertThatThrownBy(() -> bounded.presignPlayback(location, NOW.plusSeconds(30)))
                .isInstanceOfSatisfying(AppException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_PLAYBACK_EXPIRED));
        assertThatThrownBy(() -> bounded.presignPlayback(location, NOW.plusNanos(1900000000)))
                .isInstanceOfSatisfying(AppException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_PLAYBACK_EXPIRED));
        verifyNoInteractions(client);
    }

    @Test void playbackSdkFailureDoesNotExposeSignedDetails() {
        var signer = mock(S3Presigner.class);
        when(signer.presignGetObject(any(software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest.class)))
                .thenThrow(SdkClientException.create("private signing detail"));
        var bounded = new R2AudioStorage(client, signer, properties(), validation, Clock.fixed(NOW, ZoneOffset.UTC));
        var asset = new AudioAsset(mock(AdvisorResponse.class), mock(AudioUploadPolicy.class), 1024, 20971520, 1000,
                "a".repeat(64), mock(Account.class), NOW);
        assertThatThrownBy(() -> bounded.presignPlayback(new AudioAssetLocation(asset, ENDPOINT, BUCKET), NOW.plusSeconds(30)))
                .isInstanceOfSatisfying(AppException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
                    assertThat(error.getMessage()).doesNotContain("private signing detail");
                    assertThat(error.getCause()).isNull();
                });
    }

    @Test
    void realLocalSigningRestrictsUploadKeyHeadersTtlAndPrivatePreviewIncludingLegacyIds() {
        var upload = storage.presignUpload(ticket.getId(), ticket.getExpiresAt());
        assertThat(upload.url().getHost()).isEqualTo(properties().endpointUri().getHost());
        assertThat(upload.url().getPath()).isEqualTo("/" + BUCKET + "/" + ticket.getStagingKey());
        var query = query(upload.url().getRawQuery());
        assertThat(query.get("X-Amz-Expires")).isEqualTo("60");
        assertThat(query(storage.presignUpload(ticket.getId(),NOW.plusSeconds(600)).url().getRawQuery()))
                .containsEntry("X-Amz-Expires","300");
        assertThat(query.get("X-Amz-SignedHeaders")).contains("content-type", "if-none-match");
        assertThat(upload.headers()).containsEntry("content-type", java.util.List.of("audio/mpeg"))
                .containsEntry("if-none-match", java.util.List.of("*"));
        assertThat(upload.toString()).doesNotContain("X-Amz", ACCESS, SECRET);
        assertThatThrownBy(() -> upload.headers().put("content-type", java.util.List.of("audio/wav")))
                .isInstanceOf(UnsupportedOperationException.class);
        var asset = new AudioAsset(mock(AdvisorResponse.class), mock(AudioUploadPolicy.class),1024,20971520,1000,
                "a".repeat(64),mock(Account.class),NOW);
        UUID legacy = UUID.fromString("db86fca9-cedb-4495-987b-0d0386101362");
        ReflectionTestUtils.setField(asset,"id",legacy);
        ReflectionTestUtils.setField(asset,"storageKey",legacy + ".mp3");
        var preview = storage.presignPreview(new AudioAssetLocation(asset,ENDPOINT,BUCKET));
        assertThat(preview.url().getPath()).isEqualTo("/" + BUCKET + "/" + legacy + ".mp3");
        assertThat(query(preview.url().getRawQuery())).containsEntry("X-Amz-Expires","60")
                .containsEntry("response-cache-control","private, no-store");
        assertThatThrownBy(() -> storage.presignUpload(ticket.getId(),NOW)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_UPLOAD_CONFLICT));
        verifyNoInteractions(client);
    }

    @Test
    void pinnedReadPromotesExactValidatedBytesWithoutRereadingMutableStagingAndOnlyDeletesOwnedKeys() throws Exception {
        byte[] bytes = mp3(); byte[] original = bytes.clone();
        var input = pinnedInput(bytes);
        var audio = storage.readAndValidate(ticket,bytes.length);
        assertThat(audio.durationMillis()).isEqualTo(79);
        assertThat(audio.byteSize()).isEqualTo(bytes.length);
        var get = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(get.capture());
        assertThat(get.getValue().ifMatch()).isEqualTo("\"pinned\"");
        assertThat(get.getValue().key()).isEqualTo(ticket.getStagingKey());
        assertThat(input.aborted().get()).isTrue();
        bytes[0] = 0; // Simulated mutation after validation cannot replace held bytes.
        when(client.putObject(any(PutObjectRequest.class),any(RequestBody.class))).thenReturn(PutObjectResponse.builder().eTag("final-etag").build());
        var identity = AudioAsset.newIdentity(NOW.plusSeconds(1));
        UUID assetId = identity.id();
        var promoted = storage.promote(ticket,identity,audio);
        var put = ArgumentCaptor.forClass(PutObjectRequest.class);
        var body = ArgumentCaptor.forClass(RequestBody.class);
        verify(client).putObject(put.capture(),body.capture());
        assertThat(put.getValue().key()).isEqualTo(assetId + ".mp3").isNotEqualTo(ticket.getStagingKey());
        assertThat(put.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(put.getValue().ifNoneMatch()).isEqualTo("*");
        assertThat(put.getValue().contentType()).isEqualTo("audio/mpeg");
        assertThat(put.getValue().contentLength()).isEqualTo((long) original.length);
        assertThat(put.getValue().metadata()).containsEntry("upload-ticket",ticket.getId().toString()).containsEntry("sha256",audio.sha256());
        try (var held = body.getValue().contentStreamProvider().newStream()) { assertThat(held.readAllBytes()).containsExactly(original); }
        assertThat(promoted.key()).isEqualTo(assetId + ".mp3");
        assertThat(promoted.eTag()).isEqualTo("final-etag");
        storage.deletePromoted(promoted); storage.deleteStaging(ticket);
        var delete = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client,times(2)).deleteObject(delete.capture());
        assertThat(delete.getAllValues()).extracting(DeleteObjectRequest::key).containsExactly(assetId + ".mp3",ticket.getStagingKey());
        assertThat(delete.getAllValues()).allSatisfy(request -> assertThat(request.bucket()).isEqualTo(BUCKET));
        verify(client,times(1)).getObject(any(GetObjectRequest.class));
    }

    @Test
    void excessiveHeadSizeRejectsBeforeDownloading() {
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().contentLength(101L).eTag("etag").build());
        assertThatThrownBy(() -> storage.readAndValidate(ticket,100)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_FILE_TOO_LARGE));
        verify(client,never()).getObject(any(GetObjectRequest.class));
    }

    @Test
    void differentGetEtagAbortsAndNeverPromotes() {
        var changed = pinnedInput(mp3(), "other", mp3().length);
        assertThatThrownBy(() -> storage.readAndValidate(ticket,20971520)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_UPLOAD_CONFLICT));
        assertThat(changed.aborted().get()).isTrue();
        verify(client,never()).putObject(any(PutObjectRequest.class),any(RequestBody.class));
    }

    @Test
    void actualResponseOverflowIsBoundedEvenWhenHeadersClaimSmallerSize() {
        byte[] bytes = join(mp3(),new byte[]{1});
        var input = pinnedInput(bytes, "\"pinned\"", mp3().length);
        assertThatThrownBy(() -> storage.readAndValidate(ticket,mp3().length)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_FILE_TOO_LARGE));
        assertThat(input.aborted().get()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"404,AUDIO_OBJECT_NOT_FOUND", "412,AUDIO_UPLOAD_CONFLICT", "500,AUDIO_STORAGE_UNAVAILABLE"})
    void storageFailuresExposeSafeCodesWithoutSdkDetails(int status, ErrorCode code) {
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(S3Exception.builder().statusCode(status).message("private " + SECRET).build());
        assertThatThrownBy(() -> storage.readAndValidate(ticket,20971520)).isInstanceOfSatisfying(AppException.class,error -> {
            assertThat(error.getErrorCode()).isEqualTo(code);
            assertThat(error.getMessage()).doesNotContain(SECRET,"private");
            assertThat(error.getCause()).isNull();
        });
        verify(client,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {412,0})
    void collisionOrAmbiguousPromotionDoesNotDeleteAnExistingOrUnknownObject(int status) {
        var audio = validation.validate(new ByteArrayInputStream(mp3()),20971520);
        RuntimeException failure = status == 0 ? SdkClientException.create("ambiguous private " + SECRET)
                : S3Exception.builder().statusCode(status).message("existing object").build();
        when(client.putObject(any(PutObjectRequest.class),any(RequestBody.class))).thenThrow(failure);
        assertThatThrownBy(() -> storage.promote(ticket,AudioAsset.newIdentity(NOW),audio))
                .isInstanceOfSatisfying(AppException.class,error -> {
                    assertThat(error.getErrorCode()).isEqualTo(status == 0 ? ErrorCode.AUDIO_STORAGE_UNAVAILABLE : ErrorCode.AUDIO_UPLOAD_CONFLICT);
                    assertThat(error.getCause()).isNull();
                });
        verify(client,never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bucket", "stagingKey"})
    void foreignLocationOrClientChosenKeyIsRejectedBeforeIo(String field) {
        ReflectionTestUtils.setField(ticket,field,"foreign-value");
        assertThatThrownBy(() -> storage.readAndValidate(ticket,20971520)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_UPLOAD_CONFLICT));
        verifyNoInteractions(client);
    }

    private Download pinnedInput(byte[] bytes) { return pinnedInput(bytes, "\"pinned\"", bytes.length); }

    private Download pinnedInput(byte[] bytes, String getEtag, long length) {
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                .contentLength(length).eTag("\"pinned\"").contentType("untrusted/client-type").build());
        var aborted = new AtomicBoolean();
        var input = new ResponseInputStream<>(GetObjectResponse.builder().contentLength(length).eTag(getEtag).build(),
                AbortableInputStream.create(new ByteArrayInputStream(bytes), () -> aborted.set(true)));
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(input);
        return new Download(input, aborted);
    }

    private record Download(ResponseInputStream<GetObjectResponse> stream, AtomicBoolean aborted) {}

    private Map<String,String> query(String query) {
        return Arrays.stream(query.split("&")).map(part -> part.split("=",2)).collect(Collectors.toMap(part -> part[0],
                part -> URLDecoder.decode(part[1],StandardCharsets.UTF_8)));
    }
}

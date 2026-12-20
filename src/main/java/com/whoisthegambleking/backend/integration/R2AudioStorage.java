package com.whoisthegambleking.backend.integration;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.AudioValidationService;
import com.whoisthegambleking.backend.service.AudioValidationService.ValidatedAudio;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** R2 I/O only. Services must authorize ticket/assets and commit/audit acceptance separately. */
public class R2AudioStorage {
    private final S3Client client;
    private final S3Presigner presigner;
    private final AudioStorageProperties properties;
    private final AudioValidationService validation;
    private final Clock clock;

    public R2AudioStorage(S3Client client, S3Presigner presigner, AudioStorageProperties properties,
                          AudioValidationService validation, Clock clock) {
        this.client = client;
        this.presigner = presigner;
        this.properties = properties;
        this.validation = validation;
        this.clock = clock;
    }

    public SignedRequest presignUpload(UUID ticketId, Instant expiresAt) {
        requireEnabled();
        Duration remaining = Duration.between(clock.instant(), expiresAt);
        long seconds = Math.min(remaining.getSeconds(), properties.uploadUrlTtl().getSeconds());
        if (seconds < 1) throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        try {
            var signed = presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofSeconds(seconds)).putObjectRequest(PutObjectRequest.builder()
                            .bucket(properties.bucket()).key(stagingKey(ticketId)).contentType("audio/mpeg").ifNoneMatch("*").build()).build());
            if (!signed.signedHeaders().containsKey("content-type") || !signed.signedHeaders().containsKey("if-none-match")) {
                throw unavailable();
            }
            return new SignedRequest(signed.url().toURI(), signed.signedHeaders(), signed.expiration());
        } catch (SdkException | java.net.URISyntaxException failure) {
            throw unavailable();
        }
    }

    public SignedRequest presignPreview(AudioAssetLocation location) {
        requireLocation(location.getEndpoint(), location.getBucket());
        String key = location.getAsset().getId() + ".mp3";
        if (!key.equals(location.getAsset().getStorageKey())) throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        try {
            var signed = presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(properties.previewUrlTtl()).getObjectRequest(GetObjectRequest.builder()
                            .bucket(properties.bucket()).key(key).responseCacheControl("private, no-store").build()).build());
            return new SignedRequest(signed.url().toURI(), signed.signedHeaders(), signed.expiration());
        } catch (SdkException | java.net.URISyntaxException failure) {
            throw unavailable();
        }
    }

    /** Absolute gameplay cap, separate from administrator preview. Never renew a saved help window. */
    public SignedRequest presignPlayback(AudioAssetLocation location, Instant expiresAt) {
        requireLocation(location.getEndpoint(), location.getBucket());
        String key = location.getAsset().getId() + ".mp3";
        if (!key.equals(location.getAsset().getStorageKey())) throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        // SDK signs using its wall clock. Reserve one second, then validate its actual expiration.
        long seconds = Math.min(Duration.between(clock.instant(), expiresAt).getSeconds() - 1,
                properties.previewUrlTtl().getSeconds());
        if (seconds < 1) throw new AppException(ErrorCode.AUDIO_PLAYBACK_EXPIRED);
        try {
            var signed = presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofSeconds(seconds)).getObjectRequest(GetObjectRequest.builder()
                            .bucket(properties.bucket()).key(key).responseCacheControl("private, no-store").build()).build());
            if (signed.expiration().isAfter(expiresAt) || !clock.instant().isBefore(signed.expiration())) {
                throw new AppException(ErrorCode.AUDIO_PLAYBACK_EXPIRED);
            }
            return new SignedRequest(signed.url().toURI(), signed.signedHeaders(), signed.expiration());
        } catch (SdkException | java.net.URISyntaxException failure) {
            throw unavailable();
        }
    }

    public ValidatedAudio readAndValidate(AudioUploadTicket ticket, long acceptedMaxBytes) {
        requireTicket(ticket);
        if (acceptedMaxBytes <= 0) throw new IllegalArgumentException("Accepted audio limit must be positive");
        long limit = Math.min(acceptedMaxBytes, properties.serverMaxBytes());
        try {
            var head = client.headObject(HeadObjectRequest.builder().bucket(properties.bucket()).key(ticket.getStagingKey()).build());
            if (head.contentLength() == null || head.contentLength() <= 0) throw new AppException(ErrorCode.INVALID_AUDIO);
            if (head.contentLength() > limit) throw new AppException(ErrorCode.AUDIO_FILE_TOO_LARGE);
            if (head.eTag() == null || head.eTag().isBlank()) throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
            var input = client.getObject(GetObjectRequest.builder().bucket(properties.bucket()).key(ticket.getStagingKey())
                    .ifMatch(head.eTag()).build());
            try {
                if (!head.eTag().equals(input.response().eTag()) || !head.contentLength().equals(input.response().contentLength())) {
                    throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
                }
                var audio = validation.validate(input, limit);
                if (audio.byteSize() != head.contentLength()) throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
                return audio;
            } finally {
                // Abort avoids draining a rejected oversized response during connection cleanup.
                input.abort();
            }
        } catch (SdkException failure) {
            throw safeFailure(failure);
        }
    }

    public PromotedAudio promote(AudioUploadTicket ticket, AudioAsset.Identity identity, ValidatedAudio audio) {
        requireTicket(ticket);
        java.util.Objects.requireNonNull(identity);
        if (audio.byteSize() > properties.serverMaxBytes()) throw new AppException(ErrorCode.AUDIO_FILE_TOO_LARGE);
        String key = identity.id() + ".mp3";
        // Capture scalar bindings before remote I/O; mint the receipt only after a successful PUT.
        UUID uploaderId = ticket.getUploadedByAccount().getId();
        UUID familyId = ticket.getAuthSession().getId();
        UUID responseId = ticket.getAdvisorResponse().getId();
        try {
            var result = client.putObject(PutObjectRequest.builder().bucket(properties.bucket()).key(key)
                    .contentType("audio/mpeg").contentLength(audio.byteSize()).cacheControl("private, no-store")
                    .ifNoneMatch("*").metadata(Map.of("upload-ticket", ticket.getId().toString(), "sha256", audio.sha256()))
                    .build(), RequestBody.fromBytes(audio.copyBytes()));
            if (result.eTag() == null || result.eTag().isBlank()) throw unavailable();
            return new PromotedAudio(ticket.getId(), uploaderId, familyId, responseId, identity, audio, properties.endpoint(), properties.bucket(), key, result.eTag());
        } catch (SdkException failure) {
            // No automatic remote deletion after an ambiguous write or a destination conflict.
            throw safeFailure(failure);
        }
    }

    public void deleteStaging(AudioUploadTicket ticket) {
        requireTicket(ticket);
        delete(ticket.getStagingKey());
    }

    // The receipt can only be minted by this adapter after a successful create-only write.
    // Call only for known failed SQL acceptance; never compensate a committed result/replay.
    public void deletePromoted(PromotedAudio owned) {
        requireLocation(owned.endpoint, owned.bucket);
        delete(owned.key);
    }

    private void delete(String key) {
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(properties.bucket()).key(key).build());
        } catch (SdkException failure) {
            throw safeFailure(failure);
        }
    }

    private void requireTicket(AudioUploadTicket ticket) {
        requireLocation(ticket.getEndpoint(), ticket.getBucket());
        if (!stagingKey(ticket.getId()).equals(ticket.getStagingKey())) throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
    }

    private void requireLocation(String endpoint, String bucket) {
        requireEnabled();
        if (!properties.endpoint().equals(endpoint) || !properties.bucket().equals(bucket)) {
            throw new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        }
    }

    private void requireEnabled() { if (!properties.enabled()) throw unavailable(); }
    private static String stagingKey(UUID id) { return "staging/" + java.util.Objects.requireNonNull(id) + ".mp3"; }
    private static AppException unavailable() { return new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE); }

    private static AppException safeFailure(SdkException failure) {
        if (failure instanceof S3Exception service) {
            if (service.statusCode() == 404) return new AppException(ErrorCode.AUDIO_OBJECT_NOT_FOUND);
            if (service.statusCode() == 409 || service.statusCode() == 412) return new AppException(ErrorCode.AUDIO_UPLOAD_CONFLICT);
        }
        // Never propagate SDK messages, request details, signed URLs or credential causes.
        return unavailable();
    }

    public record SignedRequest(URI url, Map<String, List<String>> headers, Instant expiresAt) {
        public SignedRequest {
            headers = headers.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                    entry -> List.copyOf(entry.getValue())));
        }
        @Override public String toString() { return "SignedRequest[url=[REDACTED], headers=[REDACTED], expiresAt=" + expiresAt + "]"; }
    }

    /** Only minted after a successful create-only PUT of immutable, server-validated bytes. */
    public static final class PromotedAudio {
        private final UUID ticketId;
        private final UUID uploaderId;
        private final UUID familyId;
        private final UUID responseId;
        private final AudioAsset.Identity identity;
        private final long byteSize;
        private final long durationMillis;
        private final String sha256;
        private final String endpoint;
        private final String bucket;
        private final String key;
        private final String eTag;

        private PromotedAudio(UUID ticketId, UUID uploaderId, UUID familyId, UUID responseId,
                              AudioAsset.Identity identity, ValidatedAudio audio,
                              String endpoint, String bucket, String key, String eTag) {
            this.ticketId = ticketId;
            this.uploaderId = uploaderId;
            this.familyId = familyId;
            this.responseId = responseId;
            this.identity = identity;
            this.byteSize = audio.byteSize();
            this.durationMillis = audio.durationMillis();
            this.sha256 = audio.sha256();
            this.endpoint = endpoint; this.bucket = bucket; this.key = key; this.eTag = eTag;
        }
        public UUID ticketId() { return ticketId; }
        public UUID uploaderId() { return uploaderId; }
        public UUID familyId() { return familyId; }
        public UUID responseId() { return responseId; }
        public AudioAsset.Identity identity() { return identity; }
        public long byteSize() { return byteSize; }
        public long durationMillis() { return durationMillis; }
        public String sha256() { return sha256; }
        public String endpoint() { return endpoint; }
        public String bucket() { return bucket; }
        public String key() { return key; }
        public String eTag() { return eTag; }
        @Override public String toString() { return "PromotedAudio[owned immutable object]"; }
    }
}

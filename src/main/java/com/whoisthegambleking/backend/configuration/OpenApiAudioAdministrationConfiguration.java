package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Documents existing private audio workflows without changing storage or review behavior. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiAudioAdministrationConfiguration {
    @Bean
    OperationCustomizer audioAdministrationDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            boolean review = controller.equals("AdminAudioReviewController");
            if (!review && !controller.equals("AdminAudioController")) return operation;
            String action = handler.getMethod().getName();
            String summary = switch (action) {
                case "initiate" -> "Create or replay a private audio upload ticket";
                case "finalizeUpload" -> "Validate uploaded MP3 and accept an immutable draft receipt";
                case "get" -> "Read audio asset metadata and current revision";
                case "list" -> "List audio assets for an exact advisor response";
                case "preview" -> "Get a private administrator preview capability";
                case "policy" -> "Read the effective audio upload policy";
                case "changePolicy" -> "Change the upload limit using the current policy revision";
                case "cleanup" -> "Delete one expired ticket's staging object";
                case "approve" -> "Approve an audio asset and select it for publication";
                case "disable" -> "Disable audio and clear its current publication if selected";
                case "current" -> "Read the current audio publication and eligibility";
                case "queue" -> "List the audio review queue by status";
                default -> throw new IllegalStateException("Audio handler needs documentation");
            };
            String detail = switch (action) {
                case "initiate" -> "Requires advisorResponseId and client requestId UUIDs. Any existing text response may receive an upload, including a draft or disabled response. "
                        + "First acceptance returns 201/PENDING; the (uploader account, requestId) key replays with 200 only for the same advisor response and original active authentication family. "
                        + "A changed response returns REQUEST_ID_CONFLICT; another family returns FORBIDDEN. Pending replay may re-sign the same ticket without extending its saved expiry. "
                        + "expiresAt is min(server creation time + configured upload TTL, family expiry); default TTL 5 minutes, configured maximum 15 minutes. "
                        + "Less than one whole second remaining rejects pending signing with AUDIO_UPLOAD_EXPIRED. Completed replay needs no storage, returns completedAssetId with upload:null even after ticket expiry. "
                        + "This backend POST accepts JSON, not multipart/file bytes. For upload, issue a separate external PUT to upload.url with raw MP3 bytes and returned signed headers, "
                        + "including Content-Type: audio/mpeg and If-None-Match: *. Do not overwrite staging; an external 409/412 is a storage response, not an ApiResponse. "
                        + "Use the returned actual upload.expiresAt; it need not equal ticket.expiresAt. Upload alone neither finalizes nor approves/publishes audio.";
                case "finalizeUpload" -> "Requires the exact empty JSON object {}. Only the ticket uploader in its original active ACCOUNT family can finalize, including replay. "
                        + "Before pending ticket expiry, reads the staging object, verifies conditional object identity and actual MP3 decoding, measures bytes/duration/SHA-256, "
                        + "promotes accepted bytes to private storage, and transactionally accepts one DRAFT asset/location/receipt. Client metadata is never trusted. "
                        + "Validation uses the current policy bounded by serverMaxBytes; acceptance rechecks the current limit and expiry, rejecting at exactly expiresAt. "
                        + "First commit returns 201/replayed:false. Completed replay returns 200/replayed:true with the immutable original acceptance snapshot, "
                        + "even after ticket expiry or later review/policy changes, without reading storage. Receipt status remains DRAFT; GET the asset for its current review state. "
                        + "Remote I/O runs outside database transactions. Deferred staging cleanup after a committed acceptance does not undo success. "
                        + "404 AUDIO_OBJECT_NOT_FOUND means upload is absent; 413 means oversize; 503 distinguishes storage unavailability from validation processing timeout.";
                case "get" -> "Returns current DRAFT/APPROVED/DISABLED metadata, not file bytes, storage keys, bucket, endpoint, text or a signed URL. "
                        + "Missing asset returns AUDIO_ASSET_NOT_FOUND. Legacy metadata remains readable even without an R2 location.";
                case "list" -> "Requires advisorResponseId for an existing exact text response; lists all asset states, including legacy assets. "
                        + "Missing response returns ADVISOR_CONTENT_NOT_FOUND; existing response with no assets returns content:[].";
                case "preview" -> "Requires {}. Returns ApiResponse JSON containing url, headers and expiresAt, not audio bytes or a redirect. "
                        + "Any current ADMIN may preview DRAFT or APPROVED assets; DISABLED returns AUDIO_ASSET_STATE_CONFLICT. "
                        + "Missing/mismatched configured R2 location, including a legacy asset without a location, returns AUDIO_LOCATION_UNAVAILABLE. "
                        + "A separate external GET uses the returned URL and headers; private response cache policy is no-store. Default preview TTL 1 minute, configured maximum 5 minutes. "
                        + "This administrator preview uses configured preview TTL from signing; it has no gameplay usedAt/deadline cap or saved one-use playback window. "
                        + "It does not require approved text, an enabled advisor or current publication and does not prove remote object availability. No gameplay state/time is changed.";
                case "policy" -> "Returns maxUploadBytes and configured serverMaxBytes. With no persisted singleton, returns the effective 20971520-byte default, "
                        + "revision:0 and policyId/createdAt/updatedAt:null; reading does not insert a policy. This metadata read does not require storage availability.";
                case "changePolicy" -> "Requires positive integer maxUploadBytes <= returned serverMaxBytes and nonnegative expectedRevision. "
                        + "The upload limit defaults to 20971520 bytes (20 MiB); the server ceiling is configuration, not a client-editable field. "
                        + "Check revision before same-value no-op: stale revision returns CONCURRENT_MODIFICATION. With the current revision, an unchanged value preserves policy identity, timestamps, revision and audit, "
                        + "including leaving an unpersisted default unpersisted. First actual change persists the singleton and returns revision:1. "
                        + "Later changes increment revision and audit. Pending finalization uses the current limit; accepted historical acceptedMaxBytes is never rewritten.";
                case "cleanup" -> "Requires {}. Any current ADMIN may request cleanup of one configured-location ticket after expiry, including at exactly expiresAt, "
                        + "regardless of original uploader/family or PENDING/COMPLETED state. Before expiry returns AUDIO_UPLOAD_NOT_EXPIRED. "
                        + "Audit intent commits before remote deletion; a storage failure may leave that audit recorded. Deletes only that ticket's staging object, "
                        + "never the accepted asset, publication, ticket or receipt. Missing staging is treated as success. Repeats can record another audit. Returns 200 with data:null, not 204.";
                case "approve" -> "Requires both expectedRevision (asset GET) and expectedPublicationRevision (publication GET); each is nonnegative and neither defaults to zero. "
                        + "Both current revisions are checked before review-state/no-op checks; stale input returns CONCURRENT_MODIFICATION. "
                        + "Requires APPROVED advisor text and matching R2 asset location; DISABLED audio cannot be reapproved (AUDIO_REVIEW_STATE_CONFLICT). "
                        + "DRAFT becomes APPROVED with server reviewer/time and its own revision increment; the asset is selected as current publication with a separate publication revision increment. "
                        + "Publishing another approved asset replaces the selection without disabling the previously approved asset. Already approved/current with current revisions is a no-op. "
                        + "A disabled advisor does not prohibit administrative approval, but makes eligible:false. Approval does not contact R2 or prove object availability.";
                case "disable" -> "Requires both current nonnegative asset/publication revisions, checked before any no-op. "
                        + "DRAFT/APPROVED becomes DISABLED with an asset revision increment; approval metadata stays null if never approved and is preserved if previously approved. "
                        + "If currently selected, clears assetId and increments publication revision; disabling a nonselected asset preserves the selection. "
                        + "Already DISABLED with current revisions is a no-op. No text approval or R2 location is required. Stored bytes, history and receipts are retained.";
                case "current" -> "Requires an existing advisor response. If no publication row exists, returns assetId:null, revision:0, eligible:false, updatedAt:null without inserting a row. "
                        + "A cleared selection keeps its persisted revision/time with assetId:null. eligible checks exact selected APPROVED audio, APPROVED text, enabled advisor, "
                        + "matching configured R2 location and nonfuture review/publication timestamps. It is business-state eligibility, not R2 availability or player authorization, "
                        + "and does not issue a playback URL or substitute another historically approved asset.";
                case "queue" -> "status defaults to DRAFT; exact values are DRAFT, APPROVED, DISABLED (no ALL). Optional advisorResponseId narrows to an existing exact text response. "
                        + "An existing filter with no matches returns content:[]. Missing filtered response returns ADVISOR_CONTENT_NOT_FOUND.";
                default -> throw new IllegalStateException("Audio handler needs documentation");
            };
            boolean paged = action.equals("list") || action.equals("queue");
            if (paged) detail += " page defaults to 0 (0..10000), size to 20 (1..100); order is createdAt then id descending, with totals and empty tail pages. "
                    + "Range errors use INVALID_FILTER; invalid UUID/integer/enum conversion uses INVALID_REQUEST. No client sort field is accepted.";
            detail += review ? " Unknown, repeated or blank raw query values return INVALID_FILTER; only documented queue filters are accepted."
                    : " Unknown or repeated raw query keys return INVALID_FILTER; only documented list filters are accepted. Other query values use ordinary MVC conversion/defaults.";
            operation.setSummary(summary);
            operation.setDescription(detail + " Requires ADMIN HTTP/method gates plus current persisted ACCOUNT identity, active ADMIN account and owned active ACCOUNT authentication family. "
                    + "Persisted identity/account/family failures return FORBIDDEN (403) despite a valid JWT. No refresh cookie or CSRF is required on these Bearer routes; no Redis admission. "
                    + "Never forward application Authorization/cookies to storage or log/persist presigned capabilities. Browser storage CORS is external configuration and NOT YET VERIFIED. "
                    + "Local contract/export checks are defined in F41.9; browser/external acceptance is NOT YET DONE. Practice is skipped; real PostgreSQL/R2/browser acceptance is NOT YET VERIFIED.");
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            if (operation.getRequestBody() != null) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Required strict application/json object; unknown/duplicate fields, trailing roots and coerced scalar types are rejected. "
                        + "Required fields cannot be omitted/null. Finalize, preview and cleanup accept exactly {}. No binary/multipart payload or client storage/reviewer/measurement metadata.");
            }
            if (paged) for (var parameter : operation.getParameters()) {
                String name = parameter.getName();
                if (!name.equals("page") && !name.equals("size")) continue;
                boolean page = name.equals("page");
                var number = new Schema<Integer>().types(new LinkedHashSet<>(Set.of("integer"))).format("int32")
                        .minimum(BigDecimal.valueOf(page ? 0 : 1)).maximum(BigDecimal.valueOf(page ? 10000 : 100));
                number.setDefault(page ? 0 : 20); parameter.setSchema(number);
            }
            var generated = operation.getResponses().get("200");
            if (generated == null) throw new IllegalStateException("Concrete audio response must be generated");
            boolean replay = action.equals("initiate") || action.equals("finalizeUpload");
            var responses = new ApiResponses();
            var success = new ApiResponse().description(summary + ". " + (replay ? "200 for authorized matching replay." : "200 with ApiResponse JSON; Cache-Control: no-store."))
                    .content(generated.getContent());
            headers(success); responses.addApiResponse("200", success);
            if (replay) {
                var created = new ApiResponse().description("201 for first acceptance; replayed:false. Cache-Control: no-store.").content(generated.getContent());
                headers(created); responses.addApiResponse("201", created);
            }
            failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_FILTER, ErrorCode.UNAUTHENTICATED,
                    ErrorCode.INVALID_TOKEN, ErrorCode.FORBIDDEN, ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INTERNAL_ERROR);
            if (operation.getRequestBody() != null) failures(responses, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
            switch (action) {
                case "initiate" -> failures(responses, ErrorCode.ADVISOR_CONTENT_NOT_FOUND, ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND,
                        ErrorCode.REQUEST_ID_CONFLICT, ErrorCode.AUDIO_UPLOAD_EXPIRED, ErrorCode.AUDIO_UPLOAD_CONFLICT, ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
                case "finalizeUpload" -> failures(responses, ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND, ErrorCode.AUDIO_OBJECT_NOT_FOUND,
                        ErrorCode.AUDIO_UPLOAD_EXPIRED, ErrorCode.AUDIO_UPLOAD_CONFLICT, ErrorCode.INVALID_AUDIO,
                        ErrorCode.AUDIO_FILE_TOO_LARGE, ErrorCode.AUDIO_VALIDATION_TIMEOUT, ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
                case "cleanup" -> failures(responses, ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND, ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED,
                        ErrorCode.AUDIO_UPLOAD_CONFLICT, ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
                case "get" -> failures(responses, ErrorCode.AUDIO_ASSET_NOT_FOUND);
                case "list", "queue" -> failures(responses, ErrorCode.ADVISOR_CONTENT_NOT_FOUND);
                case "preview" -> failures(responses, ErrorCode.AUDIO_ASSET_NOT_FOUND, ErrorCode.AUDIO_ASSET_STATE_CONFLICT,
                        ErrorCode.AUDIO_LOCATION_UNAVAILABLE, ErrorCode.AUDIO_UPLOAD_CONFLICT, ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
                case "approve", "disable" -> {
                    failures(responses, ErrorCode.AUDIO_ASSET_NOT_FOUND, ErrorCode.ADVISOR_NOT_FOUND, ErrorCode.ADVISOR_CONTENT_NOT_FOUND);
                    if (action.equals("approve")) failures(responses, ErrorCode.AUDIO_APPROVAL_REQUIRES_CONTENT,
                            ErrorCode.AUDIO_REVIEW_STATE_CONFLICT, ErrorCode.AUDIO_LOCATION_UNAVAILABLE);
                }
                case "current" -> failures(responses, ErrorCode.ADVISOR_CONTENT_NOT_FOUND, ErrorCode.ADVISOR_NOT_FOUND);
                default -> { }
            }
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer audioAdministrationSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("AudioCommandRequest", "AudioReviewRequest", "AudioUploadInitiationRequest", "AudioUploadPolicyRequest")) {
                Schema<?> request = schemas.get(name);
                request.setAdditionalProperties(false);
                if (request.getProperties() != null) request.setRequired(new ArrayList<>(request.getProperties().keySet()));
            }
            Schema<?> command = schemas.get("AudioCommandRequest");
            command.setDescription("Exactly {} for finalize/preview/cleanup. No requestId, storage key, file bytes or client metadata.");
            command.setTypes(Set.of("object"));
            command.setMaxProperties(0);
            Schema<?> initiation = schemas.get("AudioUploadInitiationRequest");
            initiation.getProperties().get("requestId").setDescription("Client retry UUID scoped to uploader account; same advisor response and original active authentication family required on replay.");
            for (String name : List.of("AudioReviewRequest", "AudioUploadPolicyRequest")) {
                Schema<?> request = schemas.get(name);
                for (String field : request.getProperties().keySet()) if (field.startsWith("expected")) {
                    request.getProperties().get(field).setMinimum(BigDecimal.ZERO);
                    request.getProperties().get(field).setDescription("Required current revision from the corresponding GET; independent asset/publication/policy counter, no default or implicit zero.");
                }
            }
            Schema<?> policyRequest = schemas.get("AudioUploadPolicyRequest");
            policyRequest.getProperties().get("maxUploadBytes").setDescription("Positive integer bytes, at most configured serverMaxBytes from policy GET. Default effective policy is 20971520 bytes; ceiling is not client-editable.");
            policyRequest.setExample(Map.of("maxUploadBytes", 10485760L, "expectedRevision", 0L));
            Schema<?> reviewRequest = schemas.get("AudioReviewRequest");
            reviewRequest.setExample(Map.of("expectedRevision", 0L, "expectedPublicationRevision", 0L));
            for (String name : List.of("AudioAssetResponse", "AudioPublicationResponse", "AudioReviewResponse", "AudioUploadTicketResponse",
                    "AudioUploadAcceptanceResponse", "AudioUploadPolicyResponse")) {
                Schema<?> response = schemas.get(name);
                response.setRequired(new ArrayList<>(response.getProperties().keySet()));
            }
            Schema<?> asset = schemas.get("AudioAssetResponse");
            asset.setDescription("Current ADMIN metadata/review state, not storage location or immutable upload receipt. Accepted bytes, limit, duration and hash are server-measured historical values.");
            nullable(asset, "approvedByAccountId", "Server reviewer account UUID, null until approval; retained after disabling previously approved audio.");
            nullable(asset, "approvedAt", "Server approval Instant, null if never approved; retained on later disable.");
            for (String name : List.of("AudioAssetResponse", "AudioUploadAcceptanceResponse")) {
                Schema<?> response = schemas.get(name);
                response.getProperties().get("contentType").setEnum(List.of("audio/mpeg"));
                response.getProperties().get("contentSha256").setPattern("^[0-9a-f]{64}$");
                for (String field : List.of("byteSize", "acceptedMaxBytes", "durationMillis")) response.getProperties().get(field).setMinimum(BigDecimal.ONE);
            }
            Schema<?> receipt = schemas.get("AudioUploadAcceptanceResponse");
            receipt.setDescription("Immutable acceptance snapshot. Replays preserve asset, measured metadata and timestamps after expiry/review/policy changes; use asset GET for current state.");
            receipt.getProperties().get("status").setEnum(List.of("DRAFT"));
            receipt.getProperties().get("acceptedAt").setDescription("Persisted ticket completion Instant, strictly before ticket expiry. createdAt is the accepted asset creation time.");
            Schema<?> ticket = schemas.get("AudioUploadTicketResponse");
            nullable(ticket, "completedAssetId", "Null for PENDING; accepted asset UUID for COMPLETED.");
            nullable(ticket, "upload", "External PUT request capability for PENDING; null for COMPLETED replay. Actual signed expiry can differ from ticket expiry. Never forward application credentials.");
            Schema<?> publication = schemas.get("AudioPublicationResponse");
            publication.setDescription("Exact response's current selection. Absent row is revision:0/eligible:false/assetId:null/updatedAt:null without an insert; cleared row retains its persisted revision/time.");
            nullable(publication, "assetId", "Null when no selection exists, including an absent row and a cleared persisted publication.");
            nullable(publication, "updatedAt", "Null only for absent publication; retained server update time after a selection is cleared.");
            publication.getProperties().get("eligible").setDescription("Current business-state eligibility only; not proof of R2 availability, a signed capability or player authorization.");
            Schema<?> policy = schemas.get("AudioUploadPolicyResponse");
            policy.setDescription("Effective policy and configured server ceiling. Unpersisted default has revision:0 and null identity/timestamps; GET and unchanged default PUT do not insert it.");
            for (String field : List.of("policyId", "createdAt", "updatedAt")) nullable(policy, field, "Null for the unpersisted effective default; populated when a policy is persisted.");
        };
    }

    private void nullable(Schema<?> parent, String field, String description) {
        Schema<?> original = parent.getProperties().get(field);
        parent.addProperty(field, new Schema<>().anyOf(List.of(original, new Schema<>().types(Set.of("null")))).description(description));
    }

    private void headers(ApiResponse response) {
        response.addHeaderObject("X-Request-ID", new Header().$ref("#/components/headers/XRequestId"))
                .addHeaderObject("Cache-Control", new Header().$ref("#/components/headers/CacheControl"));
    }

    private void failures(ApiResponses responses, ErrorCode... codes) {
        for (var code : codes) {
            var response = responses.computeIfAbsent(Integer.toString(code.getStatus().value()), ignored -> {
                var failure = new ApiResponse().description("").content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/ApiFailure"))));
                headers(failure); failure.addExtension("x-error-codes", new ArrayList<String>()); return failure;
            });
            @SuppressWarnings("unchecked")
            var names = (List<String>) response.getExtensions().get("x-error-codes");
            if (!names.contains(code.name())) {
                names.add(code.name()); response.setDescription(response.getDescription() + code.name() + ": " + code.getMessage() + ". ");
            }
        }
    }
}

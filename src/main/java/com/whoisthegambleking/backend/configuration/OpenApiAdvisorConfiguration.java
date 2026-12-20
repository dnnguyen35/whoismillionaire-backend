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

/** Existing advisor/text administration contracts; no changes to review, gameplay or authorization. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiAdvisorConfiguration {
    @Bean
    OperationCustomizer advisorDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            boolean advisor = controller.equals("AdminAdvisorController");
            if (!advisor && !controller.equals("AdminAdvisorContentController")) return operation;
            String action = handler.getMethod().getName();
            boolean create = action.equals("create");
            boolean list = advisor && (action.equals("list") || action.equals("responses"));
            boolean review = !advisor && (action.equals("approve") || action.equals("disable"));
            String summary;
            String description;
            if (advisor) {
                summary = switch (action) {
                    case "create" -> "Create an enabled advisor profile";
                    case "list" -> "List advisor profiles";
                    case "get" -> "Read an advisor profile and revision";
                    case "changeEnabled" -> "Enable or disable an advisor using its current revision";
                    case "responses" -> "List all text responses belonging to an advisor";
                    default -> throw new IllegalStateException("Advisor handler needs documentation");
                };
                description = switch (action) {
                    case "create" -> "Creates a new profile with enabled:true and revision:0; returns 201 with the full AdvisorResponse. "
                            + "displayName is required nonblank text, with raw cap 100 Java UTF-16 units before strip(). "
                            + "Only outer whitespace is stripped; internal whitespace and case are preserved. Duplicate display names are allowed. "
                            + "No advisor content or audio is created or approved. Repeated creation produces another identity, not a requestId replay.";
                    case "list" -> "Lists enabled and disabled profiles, newest createdAt then advisorId descending. "
                            + "No enabled/status/name filters or client sort contract are implemented; ordinary MVC query binding applies.";
                    case "get" -> "Returns only advisorId, displayName, enabled, createdAt, updatedAt and revision. "
                            + "Missing advisorId returns ADVISOR_NOT_FOUND (404). Profile data does not include scripts, audio or account details.";
                    case "changeEnabled" -> "Body requires enabled and a nonnegative expectedRevision from the advisor GET. "
                            + "A stale revision returns CONCURRENT_MODIFICATION (409), even if enabled already equals the requested value. "
                            + "With the current revision, the same value is a no-op preserving revision, updatedAt and audit rows. "
                            + "An actual transition increments revision, records server updatedAt and writes an audit. "
                            + "Disabling the advisor does not rewrite, delete or disable its stored text; it excludes that advisor from new gameplay selection "
                            + "and current audio eligibility. Re-enabling does not approve any draft text or audio.";
                    case "responses" -> "Lists this advisor's DRAFT, APPROVED and DISABLED text responses, newest createdAt then responseId descending. "
                            + "Includes exact historical question-version bindings and approval metadata. An existing advisor with no responses returns content:[]; "
                            + "a missing advisor returns ADVISOR_NOT_FOUND (404). Disabled advisors remain administratively readable. "
                            + "No role/status/question-version filters or client sort contract are implemented.";
                    default -> throw new IllegalStateException("Advisor handler needs documentation");
                };
            } else {
                summary = switch (action) {
                    case "create" -> "Create an immutable advisor text draft";
                    case "get" -> "Read an advisor text response and its review state";
                    case "approve" -> "Approve a text draft using its current revision";
                    case "disable" -> "Disable advisor text using its current revision";
                    default -> throw new IllegalStateException("Advisor-content handler needs documentation");
                };
                description = switch (action) {
                    case "create" -> "Creates a new DRAFT with revision:0 and null approvedByAccountId/approvedAt; returns 201 with AdvisorContentResponse. "
                            + "Requires an existing advisor and an exact immutable questionVersionId, including a historical version; never substitutes the current question version. "
                            + "role is PHONE_A_FRIEND or ASK_EXPERTS and suggestedOption is exactly uppercase A-D. It is advice and can intentionally differ from the correct answer. "
                            + "contentText is required nonblank text, with raw cap 4000 Java UTF-16 units before strip(); only outer whitespace is stripped. "
                            + "Text, advisor/version/role/option bindings remain immutable. Changes require a new draft identity; duplicate bindings/text can create distinct drafts. "
                            + "A disabled advisor may receive new drafts. Creation does not auto-approve generated text, create audio, consume a gameplay lifeline or extend any deadline. "
                            + "Missing advisor returns ADVISOR_NOT_FOUND; missing question version returns QUESTION_VERSION_NOT_FOUND (404).";
                    case "get" -> "Returns the full ADMIN text projection for any DRAFT/APPROVED/DISABLED state, with exact saved version/role/option, "
                            + "review metadata and revision. Missing responseId returns ADVISOR_CONTENT_NOT_FOUND (404). "
                            + "No question bank, answer key or explanation is added by this projection; the text itself is administrative content, not a public script endpoint.";
                    case "approve" -> "Requires nonnegative expectedRevision from the content GET. The revision is checked before review state: "
                            + "stale input returns CONCURRENT_MODIFICATION (409). DRAFT becomes APPROVED, increments revision and writes an audit; "
                            + "approvedByAccountId is the server-authorized ADMIN account and approvedAt is server time, never client input. "
                            + "Already APPROVED with the current revision is a no-op preserving approval metadata, revision, updatedAt and audit rows. "
                            + "DISABLED with the current revision returns ADVISOR_CONTENT_STATE_CONFLICT (409); create a new draft instead of reapproving it. "
                            + "A disabled advisor does not prevent administrative text approval. Text approval alone does not approve or publish audio, "
                            + "and gameplay still checks current advisor/content eligibility.";
                    case "disable" -> "Requires nonnegative expectedRevision; stale input returns CONCURRENT_MODIFICATION (409), even if already DISABLED. "
                            + "DRAFT or APPROVED becomes DISABLED with a new revision, server updatedAt and audit. "
                            + "If never approved, approvedByAccountId/approvedAt stay null; if previously approved, both retain the original approval metadata. "
                            + "Already DISABLED with the current revision is a no-op preserving all metadata and audit rows. "
                            + "Text and bindings are preserved. Disabling prevents new use/current playback eligibility; accepted gameplay receipts retain their immutable text. "
                            + "No content edit/delete or reapproval route exists for replacing disabled text; create a new draft.";
                    default -> throw new IllegalStateException("Advisor-content handler needs documentation");
                };
            }
            if (list) description += " page defaults to 0 (0..10000), size to 20 (1..100); empty/tail pages have content:[] with totals. "
                    + "Numeric conversion errors use INVALID_REQUEST; service range errors use INVALID_FILTER. "
                    + "These endpoints use ordinary MVC query binding, not player endpoints' strict raw query allowlist.";
            if (review || (advisor && action.equals("changeEnabled"))) description += " Re-read the latest resource after a revision conflict; "
                    + "expectedRevision is required and never defaults to zero. A server time before the saved updatedAt also returns CONCURRENT_MODIFICATION. "
                    + "Missing target is 404. These are state/revision operations, not requestId command replay.";
            operation.setSummary(summary);
            operation.setDescription(description + " Requires ADMIN HTTP/method gates plus matching current persisted ACCOUNT identity, active ADMIN account "
                    + "and owned active ACCOUNT authentication family. Persisted eligibility failures return FORBIDDEN (403) despite an otherwise valid access JWT. "
                    + "No refresh cookie or CSRF is required on these Bearer /api/admin routes; no Redis admission or browser cookies. "
                    + "Reads do not create/review content or mutate gameplay. Local contract/export checks are defined in F41.9; browser/external acceptance is NOT YET DONE. "
                    + "Practice is skipped; real PostgreSQL/browser/external acceptance is NOT YET VERIFIED.");
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            if (operation.getRequestBody() != null) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Strict JSON object. Required fields cannot be omitted or null; unknown/duplicate fields, trailing roots "
                        + "and ambiguous scalar/enum types are rejected. Client status, reviewer and timestamps cannot override server review metadata.");
            }
            if (list) for (var parameter : operation.getParameters()) {
                if (!parameter.getName().equals("page") && !parameter.getName().equals("size")) continue;
                boolean page = parameter.getName().equals("page");
                var number = new Schema<Integer>();
                number.types(new LinkedHashSet<>(Set.of("integer"))).format("int32")
                        .minimum(BigDecimal.valueOf(page ? 0 : 1)).maximum(BigDecimal.valueOf(page ? 10000 : 100));
                number.setDefault(page ? 0 : 20); parameter.setSchema(number);
            }
            var generated = operation.getResponses().get("200");
            if (generated == null) throw new IllegalStateException("Concrete advisor response must be generated");
            var success = new ApiResponse().description(summary + ". Returns " + (create ? "201 for each newly created identity." : "200, including current-revision no-ops where applicable."))
                    .content(generated.getContent());
            headers(success);
            var responses = new ApiResponses().addApiResponse(create ? "201" : "200", success);
            failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.UNAUTHENTICATED, ErrorCode.INVALID_TOKEN,
                    ErrorCode.FORBIDDEN, ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INTERNAL_ERROR);
            if (operation.getRequestBody() != null) failures(responses, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
            if (list) failures(responses, ErrorCode.INVALID_FILTER);
            if (advisor && !create && !action.equals("list")) failures(responses, ErrorCode.ADVISOR_NOT_FOUND);
            if (!advisor && create) failures(responses, ErrorCode.ADVISOR_NOT_FOUND, ErrorCode.QUESTION_VERSION_NOT_FOUND);
            if (!advisor && !create) failures(responses, ErrorCode.ADVISOR_CONTENT_NOT_FOUND);
            if (!advisor && action.equals("approve")) failures(responses, ErrorCode.ADVISOR_CONTENT_STATE_CONFLICT);
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer advisorSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("AdvisorCreateRequest", "AdvisorEnabledRequest", "AdvisorContentRequest", "AdvisorContentReviewRequest")) {
                Schema<?> request = schemas.get(name);
                request.setAdditionalProperties(false);
                request.setRequired(new ArrayList<>(request.getProperties().keySet()));
                Schema<?> revision = request.getProperties().get("expectedRevision");
                if (revision != null) {
                    revision.setDescription("Required current resource revision from GET; no default, no implicit zero or requestId replay.");
                    revision.setMinimum(BigDecimal.ZERO);
                }
            }
            Schema<?> create = schemas.get("AdvisorCreateRequest");
            create.getProperties().get("displayName").setMinLength(1);
            create.getProperties().get("displayName").setDescription("Required nonblank text; raw cap 100 Java UTF-16 units before outer strip(). "
                    + "Internal whitespace and case are preserved. JSON Schema length counts code points; the server's UTF-16 cap also applies.");
            create.getProperties().get("displayName").setExample("Example advisor");
            Schema<?> content = schemas.get("AdvisorContentRequest");
            content.getProperties().get("questionVersionId").setDescription("Exact immutable question-version UUID, including historical versions; not a source ID or current-version shortcut.");
            content.getProperties().get("suggestedOption").setPattern("^[A-D]$");
            content.getProperties().get("contentText").setMinLength(1);
            content.getProperties().get("contentText").setDescription("Required nonblank advice for the exact version/role/option. Raw cap 4000 Java UTF-16 units before outer strip(); "
                    + "internal whitespace is preserved. JSON Schema length counts code points. Text and bindings cannot be edited after creation.");
            content.getProperties().get("contentText").setExample("Synthetic advisor suggestion for option B.");
            for (String name : List.of("AdvisorResponse", "AdvisorContentResponse")) {
                Schema<?> response = schemas.get(name);
                response.setRequired(new ArrayList<>(response.getProperties().keySet()));
                response.getProperties().get("revision").setDescription("Persisted optimistic revision, independent for advisor profile and each text response. Send it as expectedRevision on that resource's mutation.");
            }
            Schema<?> advisor = schemas.get("AdvisorResponse");
            advisor.setDescription("Administrative profile only. New profiles are enabled; changing enabled does not rewrite text or approve content/audio.");
            Schema<?> response = schemas.get("AdvisorContentResponse");
            response.setDescription("ADMIN text projection with immutable advisor/version/role/option/text and current review state. "
                    + "Approval is manual. Audio approval/publication and gameplay eligibility remain separate.");
            response.getProperties().get("suggestedOption").setPattern("^[A-D]$");
            nullable(response, "approvedByAccountId", "Server-authorized reviewer ACCOUNT ID, not player ID. Null until approved; preserved when approved content is disabled. "
                    + "DISABLED before approval still has null metadata.");
            nullable(response, "approvedAt", "Server approval Instant, null until approved; retained after later disable. Current-revision no-ops do not change it.");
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

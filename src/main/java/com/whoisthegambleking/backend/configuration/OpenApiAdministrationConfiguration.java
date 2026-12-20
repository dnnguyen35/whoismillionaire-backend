package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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

/** Existing administrative contracts only. Does not strengthen or otherwise change runtime authorization. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiAdministrationConfiguration {
    private static final Set<String> CONTROLLERS = Set.of("AdminQuestionController", "AccountAdministrationController", "AdminGameRuleController");

    @Bean
    OperationCustomizer administrationDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            if (!CONTROLLERS.contains(controller)) return operation;
            String action = handler.getMethod().getName();
            boolean questions = controller.equals("AdminQuestionController");
            boolean account = controller.equals("AccountAdministrationController");
            boolean upload = questions && action.equals("importQuestions");
            boolean update = questions && action.equals("update");
            boolean status = questions && action.equals("status");
            boolean create = !questions && !account && action.equals("create");
            boolean activate = !questions && !account && action.equals("activate");
            String title;
            String detail;
            if (questions) {
                title = switch (action) {
                    case "importQuestions" -> "Import and activate a question-bank JSON file, or preview";
                    case "search" -> "Search current administrative question versions";
                    case "get" -> "Read an administrative question version";
                    case "versions" -> "List immutable versions of one question";
                    case "update" -> "Create a new version of an existing question";
                    case "status" -> "Change the current question's publication status";
                    default -> throw new IllegalStateException("Question handler needs documentation");
                };
                detail = switch (action) {
                    case "importQuestions" -> "Send multipart/form-data with required file part named file and optional preview (default false). "
                            + "File content is a JSON array matching QuestionBankImport, not a JSON request envelope; part MIME is not used to validate content. "
                            + "Strict file parser rejects duplicate/unknown keys, trailing roots and scalar/fractional coercion with INVALID_JSON (400). "
                            + "Valid syntax with domain errors (including [] or JSON null) returns an ImportReport: preview gives 200/error:null; "
                            + "preview=false gives 422/IMPORT_VALIDATION_FAILED with NON-NULL report data. The whole batch is validated before any write. "
                            + "Service file cap is 10 MiB, inclusive; larger files return FILE_TOO_LARGE (413). Servlet configuration also limits file10MB/request11MB; "
                            + "MockMvc checks do not establish real servlet/proxy upload acceptance. "
                            + "Preview estimates created/updated/skipped without writes or audit, and reserves no future outcome. Default upload or preview=false is atomic and audited, "
                            + "creates ACTIVE questions or new ACTIVE content versions and preserves history. Identical DRAFT/DISABLED questions are activated without a new version "
                            + "and count as updated; identical ACTIVE content is skipped. No separate approval is needed for uploaded questions. "
                            + "Repeated commit can add another summary audit even when all content is skipped; there is no requestId replay receipt.";
                    case "search" -> "Returns only each question's current content version, including answer/explanation for ADMIN. "
                            + "text is case-insensitive question-text containment with literal SQL wildcard characters escaped; blank text adds no text predicate. "
                            + "category/subcategory/conceptKey are exact code/key filters, each text filter raw cap200 UTF-16 units. "
                            + "tier is1..3,difficulty1..10,status is optional DRAFT/ACTIVE/DISABLED; omitted status includes all. "
                            + "Sort allowlist:sourceId(default),tier,difficulty,createdAt; direction exactly asc(default)/desc,with sourceId ascending as stable tie-break. "
                            + "page defaults0 and must be nonnegative int32; there is no explicit10000/100000 page ceiling here. size defaults20,range1..100. Empty/tail content is [].";
                    case "get" -> "sourceId is the external source string, not internal BIGINT or version UUID. Omit version to read current; "
                            + "an explicit missing version, including a nonpositive one, returns QUESTION_VERSION_NOT_FOUND (404). "
                            + "Missing source returns QUESTION_NOT_FOUND (404). Historical content carries the question's CURRENT status, not a historical status snapshot.";
                    case "versions" -> "Returns all preserved content versions of this sourceId, newest version number first. "
                            + "page defaults0,nonnegative int32 without an explicit page ceiling; size defaults20,range1..100. "
                            + "An unknown source returns QUESTION_NOT_FOUND; an empty tail has content:[]. Status is the question's current status for every version.";
                    case "update" -> "PUT is a complete canonical QuestionImportRequest, not a partial patch. Body id must exactly match sourceId BEFORE normalization, "
                            + "otherwise QUESTION_ID_MISMATCH (400); source must already exist. Domain failures return422 with ImportReport data and IMPORT_VALIDATION_FAILED. "
                            + "Changed normalized content creates a new immutable version and resets current status to DRAFT; identical content is skipped, preserving status/version. "
                            + "Returns200 ImportReport,not QuestionResponse;uses the same atomic import/audit path and no client revision/requestId contract. "
                            + "This body uses ordinary MVC JSON binding; do not assume the uploaded file's strict duplicate/unknown/coercion policy applies here.";
                    case "status" -> "PATCH requires status:DRAFT/ACTIVE/DISABLED. A changed status is audited without rewriting immutable versions. "
                            + "Setting the same status is a no-op without a new audit. Missing source returns QUESTION_NOT_FOUND. "
                            + "No expectedRevision/requestId is accepted as a business concurrency contract;uses database locking. Ordinary MVC JSON binding applies.";
                    default -> throw new IllegalStateException("Question handler needs documentation");
                };
                detail += " Requires signed ADMIN Bearer via HTTP/controller role gates. These existing question services do NOT recheck current persisted account/family eligibility; "
                        + "locking/revoking a session does not blacklist an otherwise valid ADMIN access JWT here before expiry. "
                        + "Do not expose QuestionResponse to players: it intentionally contains protected answer and explanation fields.";
            } else if (account) {
                title = "Lock or unlock an existing account";
                detail = "Requires status:ACTIVE/LOCKED and a current persisted active ADMIN account/identity/authentication family. "
                        + "Caller cannot lock their own account. Target accountId must be account-linked to a player; missing target returns ACCOUNT_NOT_FOUND. "
                        + "On actual transition to LOCKED,atomically invalidate password-reset credentials,revoke all target refresh families and write a safe audit. "
                        + "Unlocking never resurrects old refresh/reset credentials;sign in again. Same-status calls return the existing updatedAt without a new audit. "
                        + "Only accountId/status/updatedAt are returned; no email,credentials,role changes or account discovery endpoint is provided. "
                        + "Existing access JWTs remain stateless;endpoints with persisted-state checks can reject them,while question administration has its documented JWT-only role boundary. "
                        + "No expectedRevision/requestId input contract. Strict JSON rejects unknown/duplicate fields,trailing roots and enum/type coercion.";
            } else {
                title = switch (action) {
                    case "create" -> "Create an immutable game-rule version";
                    case "list" -> "List immutable game-rule summaries";
                    case "get" -> "Read one immutable game-rule definition";
                    case "activation" -> "Read the CHALLENGE rule activation and revision";
                    case "activate" -> "Activate a CHALLENGE rule using its current revision";
                    default -> throw new IllegalStateException("Rule handler needs documentation");
                };
                detail = switch (action) {
                    case "create" -> "Creates a new version and audit with201/ruleSetId only;does NOT activate it. No update/delete endpoint exists for immutable definitions. "
                            + "tiers has exactly3 entries in catalog tier1/2/3 order;quotas0..100 sum to levels length1..100. "
                            + "Each answerSeconds1..3600,presentationSeconds1..300,inactivitySeconds1..604800. "
                            + "Ordered positive total scores strictly increase (not amounts to add);every guaranteed flag is required. "
                            + "At least one timing mode must be allowed and defaultTimerEnabled must choose an allowed mode. "
                            + "maxPerSubcategory is1..100;omitted or null uses2. Custom validation returns VALIDATION_ERROR with field details. "
                            + "Repeated creation is a new version,not requestId replay.";
                    case "list" -> "Returns summaries only,ordered createdAt descending then ruleSetId descending. "
                            + "page defaults0,range0..10000;size defaults20,range1..100. Empty/tail pages retain totals and content:[].";
                    case "get" -> "Returns the full saved immutable definition with server-assigned tier numbers and level questionNumber fields. "
                            + "Missing ruleSetId returns GAME_RULE_NOT_FOUND. This endpoint does not modify or activate rules.";
                    case "activation" -> "Only mode CHALLENGE exists. An unconfigured activation returns200 with ruleSetId:null,activatedAt:null,revision:0, "
                            + "not GAME_RULE_UNAVAILABLE. Creating rules/startup does not automatically activate them.";
                    case "activate" -> "Only mode CHALLENGE exists. Body requires ruleSetId and nonnegative expectedRevision from the activation GET. "
                            + "A stale revision returns CONCURRENT_MODIFICATION (409),even when the target rule is already active. "
                            + "With the current revision,selecting the already-active rule is a no-op preserving revision/activatedAt/audit. "
                            + "Selecting another existing rule increments revision and records server activatedAt/audit;missing target returns GAME_RULE_NOT_FOUND. "
                            + "Activation affects future session creation only;existing runs retain their saved rule version and timing.";
                    default -> throw new IllegalStateException("Rule handler needs documentation");
                };
                detail += " Requires both ADMIN HTTP/method gates and fresh persisted ADMIN identity,active account and owned active ACCOUNT family; "
                        + "persisted eligibility failure returns FORBIDDEN. Rule create/activation bodies use strict JSON,including nested fields:no unknown/duplicate keys,trailing roots or scalar coercion.";
            }
            operation.setSummary(title);
            operation.setDescription(detail + " Bearer alone is the application credential;no refresh cookie or CSRF required on /api/admin routes. "
                    + "These operations do not use Redis admission or set browser cookies. Query binding uses ordinary MVC/service validation,not the strict raw query allowlist used by player query controllers. "
                    + "Practice is skipped;ADM01 account/ticket/audit browsing is NOT YET IMPLEMENTED. Local contract/export checks are defined in F41.9; browser/external acceptance is NOT YET DONE. "
                    + "Real PostgreSQL/browser/transport acceptance is NOT YET VERIFIED.");
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            if (operation.getParameters() != null) for (var parameter : operation.getParameters()) parameter(parameter, questions);
            if (operation.getRequestBody() != null) {
                operation.getRequestBody().setRequired(true);
                if (upload) operation.getRequestBody().setDescription("Required multipart file containing a JSON array matching components/schemas/QuestionBankImport;preview defaults false and activates imported questions. "
                        + "The part's MIME label is not an enforcement boundary. File parsing and row-validation errors are distinct.");
            }
            var generated = operation.getResponses().get("200");
            if (generated == null) throw new IllegalStateException("Concrete ADMIN response must be generated");
            var success = new ApiResponse().description(title + ". Returns " + (create ? "201." : "200."))
                    .content(generated.getContent());
            headers(success);
            var responses = new ApiResponses().addApiResponse(create ? "201" : "200", success);
            failures(responses, ErrorCode.UNAUTHENTICATED, ErrorCode.INVALID_TOKEN, ErrorCode.FORBIDDEN, ErrorCode.INVALID_REQUEST, ErrorCode.INTERNAL_ERROR);
            if (!questions || upload || update || status) failures(responses, ErrorCode.CONCURRENT_MODIFICATION);
            if (upload || update || status || create || activate || account) failures(responses, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
            if (upload) failures(responses, ErrorCode.INVALID_JSON, ErrorCode.FILE_TOO_LARGE);
            if (questions && (action.equals("search") || action.equals("versions"))) failures(responses, ErrorCode.INVALID_FILTER);
            if (questions && !upload && !action.equals("search")) failures(responses, ErrorCode.QUESTION_NOT_FOUND);
            if (questions && action.equals("get")) failures(responses, ErrorCode.QUESTION_VERSION_NOT_FOUND);
            if (update) failures(responses, ErrorCode.QUESTION_ID_MISMATCH);
            if (status || create || activate || account) failures(responses, ErrorCode.VALIDATION_ERROR);
            if (account) failures(responses, ErrorCode.ACCOUNT_NOT_FOUND);
            if (!questions && !account && action.equals("list")) failures(responses, ErrorCode.INVALID_FILTER);
            if (!questions && !account && (action.equals("get") || activate)) failures(responses, ErrorCode.GAME_RULE_NOT_FOUND);
            if (upload || update) {
                var invalid = new ApiResponse().description("IMPORT_VALIDATION_FAILED:valid JSON with domain errors;no data written. Non-null ImportReport data plus error.")
                        .content(generated.getContent());
                invalid.addExtension("x-error-codes", List.of(ErrorCode.IMPORT_VALIDATION_FAILED.name()));
                headers(invalid); responses.addApiResponse("422", invalid);
            }
            operation.setResponses(responses);
            return operation;
        };
    }

    private void parameter(Parameter parameter, boolean questions) {
        String name = parameter.getName();
        if (name.equals("page") || name.equals("size")) {
            var value = new Schema<Integer>(); value.types(new LinkedHashSet<>(Set.of("integer"))).format("int32");
            boolean page = name.equals("page"); value.setDefault(page ? 0 : 20); value.setMinimum(BigDecimal.valueOf(page ? 0 : 1));
            if (!page) value.setMaximum(BigDecimal.valueOf(100));
            else if (!questions) value.setMaximum(BigDecimal.valueOf(10000));
            parameter.setSchema(value);
        } else if (questions && List.of("text", "category", "subcategory", "conceptKey").contains(name)) {
            parameter.setSchema(new Schema<>().types(new LinkedHashSet<>(Set.of("string"))).maxLength(200));
            parameter.setDescription("Optional raw filter cap200 UTF-16 units;service matching is described by this operation.");
        } else if (questions && (name.equals("tier") || name.equals("difficulty"))) {
            parameter.setSchema(integer(1, name.equals("tier") ? 3 : 10));
        } else if (questions && (name.equals("sort") || name.equals("direction"))) {
            var value = new Schema<String>(); value.types(new LinkedHashSet<>(Set.of("string")));
            value.setEnum(name.equals("sort") ? List.of("sourceId", "tier", "difficulty", "createdAt") : List.of("asc", "desc"));
            value.setDefault(name.equals("sort") ? "sourceId" : "asc"); parameter.setSchema(value);
        } else if (name.equals("sourceId")) parameter.setDescription("External source string such as Q00001,not the generated internal BIGINT or version UUID.");
    }

    @Bean
    OpenApiCustomizer administrationSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("QuestionResponse", "ImportReport", "ImportError", "AccountStatusResponse", "GameRuleCreatedResponse",
                    "GameRuleResponse", "GameRuleSummaryResponse", "GameRuleActivationResponse")) {
                Schema<?> schema = schemas.get(name); schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
            }
            Schema<?> question = schemas.get("QuestionResponse");
            question.setDescription("ADMIN only:full saved content,answer and explanation;status is the question's CURRENT status even for historical content. Never a player question DTO.");
            question.getProperties().get("id").setDescription("Unique source string,distinct from internalId BIGINT and immutable versionId UUID.");
            question.addProperty("options", options());
            Schema<?> request = schemas.get("QuestionImportRequest");
            request.setRequired(new ArrayList<>(request.getProperties().keySet()));
            request.setDescription("Complete valid question row;service validation produces ImportReport errors,not bean-validation errors. File parser is strict;PUT uses ordinary MVC binding.");
            Map<String, Integer> caps = Map.of("id", 100, "category", 100, "subcategory", 100, "region", 50,
                    "question", 4000, "explanation", 8000, "conceptKey", 200);
            caps.forEach((field, cap) -> {
                Schema<?> text = request.getProperties().get(field); text.setMinLength(1); text.setMaxLength(cap);
                text.setDescription("Required nonblank text,raw cap" + cap + " Java UTF-16 units before NFC/Unicode whitespace collapse/strip. JSON Schema lengths count code points.");
            });
            request.getProperties().get("category").setDescription("Normalized code matches [A-Za-z0-9_-]+;raw cap100 UTF-16 units. Padding is normalized before code validation.");
            request.getProperties().get("subcategory").setDescription("Normalized code matches [A-Za-z0-9_-]+ within its category;raw cap100 UTF-16 units.");
            request.getProperties().get("conceptKey").setDescription("Normalized lowercase segments [a-z0-9_]+ separated by single dots;raw cap200 UTF-16 units.");
            request.addProperty("options", options()); request.addProperty("tier", integer(1, 3)); request.addProperty("difficulty", integer(1, 10));
            request.getProperties().get("difficulty").setDescription("Tier1 allows1..3,tier2 allows4..6,tier3 allows7..10.");
            request.getProperties().get("correctAnswer").setPattern("^[A-D]$");
            request.getProperties().get("question").setExample("Synthetic example question?");
            request.getProperties().get("explanation").setExample("Synthetic example explanation.");
            var fileRow = new Schema<>().types(Set.of("object")).properties(new LinkedHashMap<>(request.getProperties()))
                    .required(new ArrayList<>(request.getRequired())).additionalProperties(false);
            schemas.put("QuestionBankRow", fileRow);
            schemas.put("QuestionBankImport", new Schema<>().types(Set.of("array")).minItems(1).maxItems(10000)
                    .items(new Schema<>().$ref("#/components/schemas/QuestionBankRow"))
                    .description("Expected JSON file array;null/empty/oversized lists yield domain reports. Duplicate normalized source IDs and normalized case-insensitive duplicate options are rejected."));
            Schema<?> report = schemas.get("ImportReport");
            report.setDescription("preview/applied and created/updated/skipped counts;domain errors prevent the entire commit. "
                    + "For file uploads, updated includes activation of identical DRAFT/DISABLED content without a new version; skipped means identical ACTIVE content. "
                    + "Single-question PUT preserves status for identical content. Preview200 can have errors;commit422 includes this data with an API error.");
            Schema<?> error = schemas.get("ImportError"); nullable(error, "sourceId", "May be null for file-level failures or missing source IDs.");
            error.getProperties().get("index").setDescription("Zero-based input row index; -1 for file-level validation.");
            for (String name : List.of("AccountStatusRequest", "GameRuleActivationRequest")) schemas.get(name).setAdditionalProperties(false);
            ruleSchemas(schemas);
            Schema<?> activation = schemas.get("GameRuleActivationResponse");
            nullable(activation, "ruleSetId", "Null while CHALLENGE has no active rule;revision is0.");
            nullable(activation, "activatedAt", "Null before initial activation;preserved on same-rule/current-revision no-op.");
        };
    }

    private void ruleSchemas(Map<String, Schema> schemas) {
        // The generator's Tier/Level simple names collide between request and response records.
        var tierRequest = object(Map.of("questionCount", integer(0, 100), "answerSeconds", integer(1, 3600)), true);
        var levelRequest = object(Map.of("score", new Schema<>().types(Set.of("integer")).format("int64").minimum(BigDecimal.ONE),
                "guaranteed", new Schema<>().types(Set.of("boolean"))), true);
        var tierProperties = new LinkedHashMap<>(tierRequest.getProperties()); tierProperties.put("tier", integer(1, 3));
        var levelProperties = new LinkedHashMap<>(levelRequest.getProperties()); levelProperties.put("questionNumber", integer(1, 100));
        schemas.put("GameRuleTierRequest", tierRequest); schemas.put("GameRuleLevelRequest", levelRequest);
        schemas.put("GameRuleTierResponse", object(tierProperties, false)); schemas.put("GameRuleLevelResponse", object(levelProperties, false));
        Schema<?> request = schemas.get("GameRuleRequest");
        request.setAdditionalProperties(false);
        request.setRequired(List.of("tiers", "levels", "presentationSeconds", "inactivitySeconds", "timedAllowed", "untimedAllowed", "defaultTimerEnabled"));
        request.setDescription("Strict ordered definition:quotas sum to level count;positive total scores strictly increase;timing default must be allowed. Creation does not activate.");
        request.addProperty("tiers", array("GameRuleTierRequest", 3, 3)); request.addProperty("levels", array("GameRuleLevelRequest", 1, 100));
        request.addProperty("presentationSeconds", integer(1, 300)); request.addProperty("inactivitySeconds", integer(1, 604800));
        var cap = new Schema<>().anyOf(List.of(integer(1, 100), new Schema<>().types(Set.of("null"))))
                .description("Omitted or null defaults to2;otherwise1..100. This is the per-subcategory question cap for this saved version.");
        cap.setDefault(2); request.addProperty("maxPerSubcategory", cap);
        Schema<?> response = schemas.get("GameRuleResponse");
        response.addProperty("tiers", array("GameRuleTierResponse", 3, 3)); response.addProperty("levels", array("GameRuleLevelResponse", 1, 100));
        schemas.remove("Tier"); schemas.remove("Level");
    }

    private Schema<?> object(Map<String, Schema> fields, boolean strict) {
        var object = new Schema<>().types(Set.of("object")).properties(new LinkedHashMap<>(fields)).required(new ArrayList<>(fields.keySet()));
        if (strict) object.setAdditionalProperties(false); return object;
    }

    private Schema<?> array(String item, int min, int max) {
        return new Schema<>().types(Set.of("array")).items(new Schema<>().$ref("#/components/schemas/" + item)).minItems(min).maxItems(max);
    }

    private Schema<?> options() {
        var options = new Schema<>().types(Set.of("object")).required(List.of("A", "B", "C", "D")).additionalProperties(false);
        for (String label : List.of("A", "B", "C", "D")) options.addProperty(label, new Schema<>().types(Set.of("string")).minLength(1).maxLength(1000));
        return options.description("Exactly A-D nonblank options,raw cap1000 UTF-16 units each;distinct after normalized whitespace and case folding. Labels are stable.");
    }

    private Schema<?> integer(int min, int max) {
        return new Schema<>().types(new LinkedHashSet<>(Set.of("integer"))).format("int32").minimum(BigDecimal.valueOf(min)).maximum(BigDecimal.valueOf(max));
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
            if (!names.contains(code.name())) { names.add(code.name()); response.setDescription(response.getDescription() + code.name() + ": " + code.getMessage() + ". "); }
        }
    }
}

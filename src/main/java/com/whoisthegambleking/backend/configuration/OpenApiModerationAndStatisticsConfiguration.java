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

/** Existing privileged moderation projections and scalar event statistics; no runtime policy changes. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiModerationAndStatisticsConfiguration {
    private static final String UUID_PATTERN = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$";

    @Bean
    OperationCustomizer moderationAndStatisticsDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            boolean statistics = controller.equals("AdminStatisticsController");
            if (!statistics && !controller.equals("AdminQuestionReportController")) return operation;
            String action = handler.getMethod().getName();
            boolean review = !statistics && action.equals("review");
            String summary;
            String description;
            if (statistics) {
                summary = "Read CHALLENGE event statistics separated by timing";
                description = "Returns scalar event counts for CHALLENGE only, including guest and account players, with exactly two timing groups: timed first, untimed second. "
                        + "Both groups are returned with zero counts even without activity. There is no merged total, ranking or player identity/text projection. "
                        + "Omitting ruleSetId includes all persisted rule versions, not only the currently active version, and works without an activation. "
                        + "An explicit UUID selects that exact existing immutable rule version, including historical/unactivated rules; unknown rule returns GAME_RULE_NOT_FOUND (404). "
                        + "period defaults to ALL_TIME (periodStart/periodEnd:null). DAY is the current Vietnam calendar day; WEEK starts Monday. "
                        + "Asia/Ho_Chi_Minh server calendar determines [periodStart, periodEnd), inclusive start and exclusive end. "
                        + "DAY/WEEK include the entire calendar window, not an elapsed/rolling duration or a generatedAt cutoff. "
                        + "Each metric uses its own event timestamp: sessions.created uses createdAt; sessions.finished/outcomes use finishedAt on persisted FINISHED sessions; "
                        + "answers use answeredAt; each lifeline uses usedAt; reports.created uses report createdAt; reports.reviewed/resolved/dismissed use reviewedAt for terminal reports. "
                        + "The window does not filter a cohort by session creation time. A session/report created earlier can finish/be reviewed in this window; "
                        + "finished can exceed created, and reviewed can exceed reports.created. "
                        + "finished = won + lost + stopped + abandoned + inactivity; answers.total = correct + wrong + timeout; "
                        + "lifelines.total = fiftyFifty + askAudience + phoneAFriend + askExperts; reports.reviewed = resolved + dismissed. "
                        + "Counts read persisted events only: no timeout/inactivity reconciliation, report mutation or new gameplay work is triggered. "
                        + "generatedAt is the server capture time for criteria, not a database as-of snapshot or a cutoff excluding future-dated persisted rows. "
                        + "Only period and ruleSetId are accepted; no mode/timerEnabled/date range/player/pagination/sort filter is implemented.";
            } else {
                summary = switch (action) {
                    case "list" -> "List report metadata across players for moderation";
                    case "get" -> "Read a report with its exact historical question and private moderation detail";
                    case "review" -> "Resolve or dismiss an open report using its current revision";
                    default -> throw new IllegalStateException("Moderation handler needs documentation");
                };
                description = switch (action) {
                    case "list" -> "Returns compact ADMIN report rows across all players, including guest reporters. "
                            + "Optional status is OPEN/RESOLVED/DISMISSED; omission includes all states. Optional playerId/questionVersionId filters combine with AND. "
                            + "Valid UUID filters with no matching rows return content:[], not a missing-player/version error. "
                            + "page defaults to 0 (0..10000), size to 20 (1..100); stable order is createdAt then id descending. "
                            + "Empty tail pages preserve totals. No client sort, text search, session/date filter is implemented. "
                            + "Rows contain playerId, exact questionVersionId and revision, but omit description, reviewNote, reviewerPlayerId and question content.";
                    case "get" -> "Returns the exact saved historical question version even if replaced or its question disabled. "
                            + "ADMIN detail includes description, private reviewNote, reviewerPlayerId and question sourceId/version/text/options/correctAnswer/explanation. "
                            + "OPEN has reviewedAt/reviewNote/reviewerPlayerId:null and revision:0; terminal reports have server review metadata and revision:1. "
                            + "This privileged projection must never be used for an owner response. The safe owner view omits playerId, questionVersionId, revision, private reviewer fields and historical question content. "
                            + "Missing report returns QUESTION_REPORT_NOT_FOUND (404); no lifecycle reconciliation or data mutation occurs.";
                    case "review" -> "PATCH requires status, nonnegative expectedRevision and nonblank reviewNote. "
                            + "The raw note cap is 1000 Java UTF-16 units before strip(); outer whitespace is stripped, internal whitespace preserved. "
                            + "Checks expectedRevision before state: stale input returns CONCURRENT_MODIFICATION (409), even for a previously accepted target. "
                            + "Only OPEN -> RESOLVED or OPEN -> DISMISSED is allowed. OPEN as target or any terminal report with its current revision returns QUESTION_REPORT_STATE_CONFLICT (409). "
                            + "There is no reopen, note edit, requestId replay or idempotent terminal no-op; re-read detail after a conflict. "
                            + "Success returns 200 with full ADMIN detail, revision:1, server reviewedAt truncated to microseconds, reviewerPlayerId (player UUID, not account UUID), "
                            + "and stripped private reviewNote. The audit records only the transition and identifiers, not report/note/question text. "
                            + "Review never edits the question bank, affects scores/game lifecycle, or submits another report. "
                            + "Owner reads/submission replay show the current status/reviewedAt while keeping the note/reviewer/answer/explanation private.";
                    default -> throw new IllegalStateException("Moderation handler needs documentation");
                };
                if (!action.equals("list")) description += " reportId must be a full 36-character UUID (case-insensitive hex); malformed/short IDs return INVALID_REQUEST.";
            }
            operation.setSummary(summary);
            operation.setDescription(description + " Requires ADMIN HTTP/method gates and current persisted matching ACCOUNT identity, active ADMIN account and owned active ACCOUNT family. "
                    + "Missing/revoked/expired/wrong-type family returns UNAUTHENTICATED (401); locked/demoted/mismatched account eligibility returns FORBIDDEN (403). "
                    + "A valid signed ADMIN JWT alone does not bypass these checks. No refresh cookie or CSRF is required on these Bearer routes; no Redis admission or 429/503 quota response. "
                    + "Query keys must be allowlisted and single-valued; blank, padded, oversized or noncanonical UUID values are rejected with INVALID_FILTER (400) when raw validation is reached. "
                    + "MVC typed UUID/enum/integer conversion runs first and may return INVALID_REQUEST (400) before raw validation, even with another unsupported query key. "
                    + "All responses use ApiResponse JSON, X-Request-ID and Cache-Control: no-store, without Set-Cookie. "
                    + "Local contract/export checks are defined in F41.9; browser/external acceptance is NOT YET DONE. Practice is skipped; real PostgreSQL/browser/external acceptance is NOT YET VERIFIED.");
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            if (operation.getParameters() != null) for (var parameter : operation.getParameters()) describeParameter(parameter, statistics);
            if (review) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Required strict application/json object; omitted/null required fields and blank/oversized note fail validation. "
                        + "Unknown/duplicate fields, trailing roots and scalar coercion are rejected. Reviewer identity/time, question content and revision result are server-owned.");
            }
            var generated = operation.getResponses().get("200");
            if (generated == null) throw new IllegalStateException("Concrete moderation/statistics response must be generated");
            var success = new ApiResponse().description(summary + ". 200 with ApiResponse JSON; no-store.").content(generated.getContent());
            headers(success);
            var responses = new ApiResponses().addApiResponse("200", success);
            failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_FILTER, ErrorCode.UNAUTHENTICATED,
                    ErrorCode.INVALID_TOKEN, ErrorCode.FORBIDDEN, ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INTERNAL_ERROR);
            if (statistics) failures(responses, ErrorCode.GAME_RULE_NOT_FOUND);
            else if (!action.equals("list")) failures(responses, ErrorCode.QUESTION_REPORT_NOT_FOUND);
            if (review) failures(responses, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE, ErrorCode.QUESTION_REPORT_STATE_CONFLICT);
            operation.setResponses(responses);
            return operation;
        };
    }

    private void describeParameter(Parameter parameter, boolean statistics) {
        String name = parameter.getName();
        var schema = new Schema<>().types(new LinkedHashSet<>(Set.of("string")));
        switch (name) {
            case "page", "size" -> {
                boolean page = name.equals("page");
                var number = new Schema<Integer>().types(new LinkedHashSet<>(Set.of("integer"))).format("int32")
                        .minimum(BigDecimal.valueOf(page ? 0 : 1)).maximum(BigDecimal.valueOf(page ? 10000 : 100));
                number.setDefault(page ? 0 : 20); parameter.setSchema(number);
                parameter.setDescription("Optional single integer; raw cap 11 characters, no padding/blank. Bounds apply after typed conversion."); return;
            }
            case "reportId", "playerId", "questionVersionId", "ruleSetId" -> {
                schema.format("uuid").pattern(UUID_PATTERN).minLength(36).maxLength(36);
                parameter.setDescription(name.equals("reportId") ? "Exact report UUID, including uppercase hex; not a shortened UUID." :
                        name.equals("ruleSetId") ? "Optional exact persisted immutable rule version; omit for all versions. Unknown UUID returns GAME_RULE_NOT_FOUND." :
                        "Optional exact UUID filter; no match returns an empty page. Uppercase hex is accepted.");
            }
            case "period" -> {
                schema.setEnum(List.of("DAY", "WEEK", "ALL_TIME")); schema.setDefault("ALL_TIME"); schema.setMaxLength(8);
                parameter.setDescription("Optional exact uppercase period; omitted means ALL_TIME. DAY/WEEK use the server's Asia/Ho_Chi_Minh calendar.");
            }
            case "status" -> {
                schema.setEnum(List.of("OPEN", "RESOLVED", "DISMISSED")); schema.setMaxLength(9);
                parameter.setDescription("Optional exact uppercase report status; omit for all states. Blank is invalid, not an implicit OPEN.");
            }
            default -> throw new IllegalStateException("Undocumented " + (statistics ? "statistics" : "moderation") + " parameter: " + name);
        }
        parameter.setSchema(schema);
    }

    @Bean
    OpenApiCustomizer moderationAndStatisticsSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            Schema<?> request = schemas.get("QuestionReportReviewRequest");
            request.setAdditionalProperties(false);
            request.setRequired(new ArrayList<>(request.getProperties().keySet()));
            request.getProperties().get("expectedRevision").setMinimum(BigDecimal.ZERO);
            request.getProperties().get("expectedRevision").setDescription("Current report revision from ADMIN GET, required without a default. Checked before terminal state; stale input returns409 CONCURRENT_MODIFICATION.");
            request.getProperties().get("status").setDescription("JSON accepts OPEN/RESOLVED/DISMISSED; only RESOLVED or DISMISSED on an OPEN report succeeds. OPEN target returns409 QUESTION_REPORT_STATE_CONFLICT.");
            request.getProperties().get("reviewNote").setMinLength(1);
            request.getProperties().get("reviewNote").setDescription("Required nonblank private ADMIN note. Raw cap1000 Java UTF-16 units before outer strip(); internal whitespace preserved. JSON Schema length counts code points; server UTF-16 cap also applies.");
            request.setExample(Map.of("status", "RESOLVED", "expectedRevision", 0L, "reviewNote", "Synthetic moderation note."));
            for (String name : List.of("AdminQuestionReportResponse", "AdminQuestionReportDetailResponse", "ReportedQuestionResponse",
                    "AdminStatisticsResponse", "Timing", "Sessions", "Answers", "Lifelines", "Reports")) {
                Schema<?> response = schemas.get(name);
                response.setRequired(new ArrayList<>(response.getProperties().keySet()));
            }
            for (String name : List.of("AdminQuestionReportResponse", "AdminQuestionReportDetailResponse")) {
                Schema<?> response = schemas.get(name);
                nullable(response, "reviewedAt", "Null for OPEN; server review time for RESOLVED/DISMISSED.");
                response.getProperties().get("revision").setMinimum(BigDecimal.ZERO);
                response.getProperties().get("revision").setDescription("OPEN revision:0; terminal revision:1. Required as expectedRevision on review, no terminal no-op.");
            }
            Schema<?> row = schemas.get("AdminQuestionReportResponse");
            row.setDescription("Compact ADMIN metadata row across players. No description, private reviewer fields or question content; differs from the safe owner response.");
            Schema<?> detail = schemas.get("AdminQuestionReportDetailResponse");
            detail.setDescription("Privileged ADMIN detail of the exact saved historical question. Never serialize this model on an owner/player route.");
            nullable(detail, "reviewNote", "Private stripped ADMIN note, null for OPEN; never exposed to the owner or copied into audit text.");
            nullable(detail, "reviewerPlayerId", "Reviewer player UUID, not account UUID; null for OPEN, server-authorized ADMIN player on terminal review.");
            Schema<?> question = schemas.get("ReportedQuestionResponse");
            question.setDescription("ADMIN-only immutable historical question content, including answer and explanation; no substitution of a replacement/current version.");
            question.getProperties().get("correctAnswer").setPattern("^[A-D]$");
            question.getProperties().get("options").setDescription("Saved exact A/B/C/D option mapping; privileged moderation projection, never the player's unrevealed question view.");
            Schema<?> statistics = schemas.get("AdminStatisticsResponse");
            statistics.setDescription("Persisted CHALLENGE event totals, grouped by timing. Event windows are independent of session-creation cohorts; generatedAt is capture time, not DB as-of.");
            nullable(statistics, "ruleSetId", "Null for all persisted versions, regardless of activation; UUID for one exact existing immutable rule version.");
            nullable(statistics, "periodStart", "Null for ALL_TIME; inclusive Vietnam calendar start for DAY/WEEK, serialized as an absolute Instant.");
            nullable(statistics, "periodEnd", "Null for ALL_TIME; exclusive next day/Monday boundary for DAY/WEEK; not generatedAt.");
            statistics.getProperties().get("timeZone").setEnum(List.of("Asia/Ho_Chi_Minh"));
            statistics.getProperties().get("timings").setMinItems(2);
            statistics.getProperties().get("timings").setMaxItems(2);
            statistics.getProperties().get("timings").setDescription("Exactly two rows:timerEnabled:true then false. Missing activity yields zeros, never missing rows or a merged timing group.");
            for (String name : List.of("Sessions", "Answers", "Lifelines", "Reports")) {
                Schema<?> counts = schemas.get(name);
                for (var field : counts.getProperties().values()) field.setMinimum(BigDecimal.ZERO);
            }
            schemas.get("Sessions").setDescription("created at session.createdAt; finished and each terminal outcome at finishedAt for FINISHED sessions. finished=won+lost+stopped+abandoned+inactivity; independent event windows can yield finished>created.");
            schemas.get("Answers").setDescription("Persisted answer events at answeredAt. total=correct+wrong+timeout; no on-read timeout reconciliation.");
            schemas.get("Lifelines").setDescription("Persisted uses at each lifeline's usedAt. total=fiftyFifty+askAudience+phoneAFriend+askExperts; no preview/playback request counts.");
            schemas.get("Reports").setDescription("created at report.createdAt; reviewed/resolved/dismissed at reviewedAt of terminal reports. reviewed=resolved+dismissed and can exceed created in a given event window; no open-backlog count.");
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

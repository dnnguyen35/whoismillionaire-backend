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
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Describes existing public metadata and owned queries/reports without changing runtime behavior. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiPlayerQueriesConfiguration {
    private static final Set<String> CONTROLLERS = Set.of("QuestionCategoryController", "GameHistoryController",
            "PlayerAchievementController", "LeaderboardController", "QuestionReportController");
    private static final String UUID_PATTERN = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$";

    @Bean
    OperationCustomizer playerQueryDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            if (!CONTROLLERS.contains(controller)) return operation;
            String action = handler.getMethod().getName();
            boolean categories = controller.equals("QuestionCategoryController");
            boolean history = controller.equals("GameHistoryController");
            boolean summary = controller.equals("PlayerAchievementController");
            boolean board = controller.equals("LeaderboardController");
            boolean reports = controller.equals("QuestionReportController");
            boolean submit = reports && action.equals("submit");
            String title;
            String detail;
            if (categories) {
                title = "List public categories and subcategories";
                detail = "Anonymous GET returns all stored categories sorted by code, with subcategories sorted by code within each category. "
                        + "These are IDs/codes only, not question content or eligible-question counts; metadata is not filtered to ACTIVE questions. "
                        + "An empty catalog returns data:[], and a category can have subcategories:[]. No pagination/filter contract is applied here. "
                        + "A supplied invalid Bearer still fails token validation. No Redis admission or browser cookie is needed.";
            } else if (history) {
                title = "List the current player's finalized CHALLENGE history";
                detail = "Owned FINISHED CHALLENGE sessions only, newest finishedAt then session ID descending. "
                        + "Includes WON, LOST, INACTIVITY, STOPPED and ABANDONED; active runs are absent. "
                        + "Omitting timerEnabled or result includes both timing modes or all terminal results respectively. "
                        + "page defaults to 0 (0..10000); size defaults to 20 (1..100). Empty and tail pages have content:[] with totals. "
                        + "Player identity remains stable across guest-to-account upgrade. No playerId or sort selector is accepted. "
                        + "Only saved terminal metadata is returned, without questions, answers or explanations.";
            } else if (summary) {
                title = "Read the current player's CHALLENGE personal summary";
                detail = "Computed from all owned finalized CHALLENGE sessions, not stored badge counters. "
                        + "Returns exactly two timing groups in order: timerEnabled:true then false, including zero counts and rules:[] when empty. "
                        + "completedCount includes every terminal result; winCount counts WON only. Each rules entry is one immutable rule version, "
                        + "ordered by rule ID, with its questionCount and counts; bestScore is the maximum final payout across all terminal results in that rule/timing group. "
                        + "Scores from different rule versions are not combined into a global best. No query parameters are accepted.";
            } else if (board) {
                title = "Read a CHALLENGE leaderboard for one rule and timing mode";
                detail = "Authenticated viewers may be guests, PLAYERs or ADMINs. Ranked participants must currently be ACTIVE PLAYER accounts, "
                        + "including runs played before guest-to-account upgrade; guests, ADMINs and locked accounts do not rank. "
                        + "Only FINISHED WON/LOST/STOPPED runs qualify; INACTIVITY/ABANDONED do not. Filter by exact rule/timing/period before choosing "
                        + "one best eligible run per player. Order by score descending, finishedAt ascending, then session ID ascending. "
                        + "rank is a unique 1-based ordinal across pages, not a shared rank for ties. Public nickname/avatar are current profile values. "
                        + "ruleSetId omitted resolves the active CHALLENGE rule once; no active rule returns GAME_RULE_UNAVAILABLE (503), "
                        + "an unknown explicit rule returns GAME_RULE_NOT_FOUND (404), unsupported timing returns GAME_TIMER_NOT_SUPPORTED (400). "
                        + "Historical rule IDs remain selectable. timerEnabled defaults to true, independently of the rule's creation default; timed and untimed never rank together. "
                        + "period defaults to ALL_TIME with periodStart/periodEnd:null. DAY uses local midnight and WEEK starts Monday, in Asia/Ho_Chi_Minh, "
                        + "using finishedAt within [periodStart, periodEnd). Absolute bounds are UTC Instants. page defaults to 0 (0..10000), size 20 (1..100), "
                        + "maximum offset 1000000. Empty/tail entries.content is [] with totals; board metadata remains present.";
            } else {
                title = submit ? "Report an encountered question" : action.equals("get") ? "Read an owned question report" : "List the current player's question reports";
                detail = submit
                        ? "Requires a durable OPEN_QUESTION receipt for the specified owned session/questionNumber, in active or finished CHALLENGE and either timing mode. "
                            + "The server derives the historical question version from the saved encounter; the client cannot choose a version. Unopened/missing encounters return QUESTION_NOT_ENCOUNTERED (404). "
                            + "Description is validated before strip(); outer whitespace is stripped, internal whitespace is preserved, raw length cap is 2000 UTF-16 units. "
                            + "requestId is unique per player in the report namespace, separate from gameplay commands. Replays reauthorize identity/family/session/encounter "
                            + "and compare session/question/stripped description: matching replay returns 200 with the same report ID and CURRENT moderation status/reviewedAt, "
                            + "not an immutable original status. New report returns 201/OPEN. Changed payload returns REQUEST_ID_CONFLICT; a new requestId for the same player/version "
                            + "returns QUESTION_ALREADY_REPORTED, including across sessions. Reporting does not pause/extend/reconcile gameplay or affect score. "
                            + "No query parameters are accepted. Redis IP admission runs before Bearer, path, query and body validation, including every replay and anonymous/malformed attempts. "
                            + "RATE_LIMITED returns 429 with Retry-After seconds; RATE_LIMIT_UNAVAILABLE fails closed with 503. These can preempt other errors."
                        : action.equals("get")
                            ? "Returns only the current safe owner projection; a missing or foreign reportId returns QUESTION_REPORT_NOT_FOUND (404). "
                                + "No query parameters are accepted. Path UUID must use the full 36-character hexadecimal/hyphen form, case-insensitive; shortened UUID forms are rejected."
                            : "Lists only the current player's reports, newest createdAt then report ID descending. Optional status is OPEN/RESOLVED/DISMISSED. "
                                + "page defaults to 0 (0..10000); size defaults to 20 (1..100). Empty/tail pages have content:[] and totals. "
                                + "No client player/version selector or sort field is accepted.";
                detail += " Owner responses contain id/sessionId/questionNumber/description/status/createdAt/reviewedAt only. "
                        + "No question bank, answer, explanation, version ID, reviewer identity, private review note or account data is exposed. "
                        + "Read endpoints do not use Redis admission; GET remains available during quota-store failure.";
            }
            if (!categories) detail += " Requires a guest or account Bearer matching current persisted identity, active linked account and active owned authentication family. "
                    + "No refresh cookie or CSRF is required. Reads never reconcile game deadlines, finalize runs or maintain counters; no new business state is written.";
            if (history || board || (reports && action.equals("list"))) detail += " Query names are allowlisted and single-valued; blank/padded/oversized values are rejected. "
                    + "Raw page/size cap is 11 characters; " + (board ? "ruleSetId cap 36, period cap 8, timerEnabled cap 5. " : history ? "result cap 16, timerEnabled cap 5. " : "status cap 9. ")
                    + "timerEnabled, where accepted, must be exactly lowercase true/false. Numeric/enum conversion runs before controller raw checks: "
                    + "unconvertible types use INVALID_REQUEST; raw policy/range/unknown/duplicate filters use INVALID_FILTER. No arbitrary sort is supported.";
            operation.setSummary(title);
            operation.setDescription(detail + " Practice is skipped; no Practice or active-session discovery endpoint is implemented. "
                    + "Local contract/export checks are defined in F41.9; browser/external acceptance is NOT YET DONE; external/browser acceptance is NOT YET VERIFIED.");
            operation.setSecurity(categories ? List.of() : List.of(new SecurityRequirement().addList("bearerAuth")));
            if (operation.getParameters() != null) for (var parameter : operation.getParameters()) describeParameter(parameter, board, reports);
            if (submit) operation.getRequestBody().setDescription("Strict JSON: required non-null requestId UUID, integer questionNumber 1..100, nonblank description (raw cap 2000 UTF-16 units). "
                    + "Unknown/duplicate fields, trailing roots and scalar coercion are rejected. No version/answer/client timestamps accepted.");
            var generated = operation.getResponses().get("200");
            if (generated == null) throw new IllegalStateException("Concrete player-query response must be generated");
            var success = new ApiResponse().description(title + ". Returns 200." + (categories ? "" : " Cache-Control: no-store.")).content(generated.getContent());
            headers(success);
            var responses = new ApiResponses().addApiResponse("200", success);
            if (submit) {
                var created = new ApiResponse().description("New report accepted: 201 with OPEN status. Cache-Control: no-store.").content(generated.getContent());
                headers(created); responses.addApiResponse("201", created);
            }
            failures(responses, ErrorCode.INVALID_TOKEN, ErrorCode.INTERNAL_ERROR);
            if (!categories) failures(responses, ErrorCode.UNAUTHENTICATED, ErrorCode.FORBIDDEN, ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INVALID_FILTER);
            if (history || board || reports) failures(responses, ErrorCode.INVALID_REQUEST);
            if (board) failures(responses, ErrorCode.GAME_RULE_UNAVAILABLE, ErrorCode.GAME_RULE_NOT_FOUND, ErrorCode.GAME_TIMER_NOT_SUPPORTED);
            if (reports && action.equals("get")) failures(responses, ErrorCode.QUESTION_REPORT_NOT_FOUND);
            if (submit) failures(responses, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE, ErrorCode.GAME_SESSION_NOT_FOUND,
                    ErrorCode.QUESTION_NOT_ENCOUNTERED, ErrorCode.REQUEST_ID_CONFLICT, ErrorCode.QUESTION_ALREADY_REPORTED,
                    ErrorCode.RATE_LIMITED, ErrorCode.RATE_LIMIT_UNAVAILABLE);
            operation.setResponses(responses);
            return operation;
        };
    }

    private void describeParameter(Parameter parameter, boolean board, boolean reports) {
        String name = parameter.getName();
        if (name.equals("page") || name.equals("size")) {
            boolean page = name.equals("page");
            var number = new Schema<Integer>();
            number.types(new LinkedHashSet<>(Set.of("integer"))).format("int32").minimum(BigDecimal.valueOf(page ? 0 : 1)).maximum(BigDecimal.valueOf(page ? 10000 : 100));
            number.setDefault(page ? 0 : 20);
            // Use a fresh schema: generator primitive schemas may otherwise share mutable bounds/defaults.
            parameter.setSchema(number);
        } else if (name.equals("timerEnabled")) {
            var timing = new Schema<Boolean>(); timing.types(new LinkedHashSet<>(Set.of("boolean")));
            if (board) timing.setDefault(true);
            parameter.setSchema(timing);
            parameter.setDescription(board ? "One board timing mode; defaults to true, not the active rule's creation default." : "Omit to include both timing modes; otherwise exactly true or false.");
        } else if (board && name.equals("period")) {
            var period = new Schema<String>(); period.types(new LinkedHashSet<>(Set.of("string")));
            period.setEnum(List.of("DAY", "WEEK", "ALL_TIME")); period.setDefault("ALL_TIME");
            parameter.setSchema(period);
        } else if ((board && name.equals("ruleSetId")) || (reports && parameter.getIn().equals("path"))) {
            // springdoc removes nullable types from path parameters after operation customizers.
            parameter.setSchema(new Schema<>().types(new LinkedHashSet<>(Set.of("string"))).format("uuid").minLength(36).maxLength(36).pattern(UUID_PATTERN));
            parameter.setDescription("Full 36-character UUID, case-insensitive. Existing v4/v7 IDs accepted; shortened forms rejected.");
        }
    }

    @Bean
    OpenApiCustomizer playerQuerySchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("CategoryResponse", "SubcategoryResponse", "PlayerAchievementResponse", "RuleAchievementResponse",
                    "LeaderboardResponse", "LeaderboardEntryResponse", "QuestionReportResponse")) {
                Schema<?> schema = schemas.get(name);
                schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
            }
            schemas.get("CategoryResponse").setDescription("Public category ID/code and code-ordered subcategories; no question content/counts. IDs are signed int64 values.");
            schemas.get("PlayerAchievementResponse").setDescription("One timing group of computed owned finalized CHALLENGE counts; response has timed then untimed, including zeros.");
            Schema<?> achievement = schemas.get("RuleAchievementResponse");
            achievement.getProperties().get("bestScore").setDescription("Maximum terminal payout for this exact rule version/timing across all terminal outcomes, not a cross-version best.");
            Schema<?> board = schemas.get("LeaderboardResponse");
            nullable(board, "periodStart", "Null for ALL_TIME; otherwise inclusive Vietnam-calendar window start as an absolute Instant.");
            nullable(board, "periodEnd", "Null for ALL_TIME; otherwise exclusive Vietnam-calendar window end as an absolute Instant.");
            board.getProperties().get("timeZone").setExample("Asia/Ho_Chi_Minh");
            Schema<?> entry = schemas.get("LeaderboardEntryResponse");
            entry.getProperties().get("rank").setDescription("Unique 1-based ordinal across pages; score ties are broken by finishedAt then session ID ascending.");
            entry.getProperties().get("nickname").setExample("Quiz Player");
            Schema<?> report = schemas.get("QuestionReportResponse");
            report.setDescription("Safe current owner view, including on replay; excludes historical question/version/answers/private moderation fields.");
            nullable(report, "reviewedAt", "Null for OPEN; moderation time for RESOLVED/DISMISSED. Replay returns current status and this timestamp.");
            report.getProperties().get("description").setDescription("Submitted description after outer strip(); interior whitespace preserved, no private reviewer note.");
            Schema<?> request = schemas.get("QuestionReportCreateRequest");
            request.setAdditionalProperties(false);
            request.setRequired(List.of("requestId", "questionNumber", "description"));
            request.getProperties().get("description").setDescription("Required nonblank string; raw cap 2000 Java UTF-16 units before strip(). JSON Schema maxLength counts code points; the server's UTF-16 cap also applies.");
            request.getProperties().get("description").setExample("Please check the wording of this question.");
            request.getProperties().get("requestId").setDescription("Client UUID unique per player in the report namespace, separate from gameplay commands. Same normalized payload replays with current review state.");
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
            if (code == ErrorCode.RATE_LIMITED) response.addHeaderObject("Retry-After", new Header().$ref("#/components/headers/RetryAfter"));
        }
    }
}

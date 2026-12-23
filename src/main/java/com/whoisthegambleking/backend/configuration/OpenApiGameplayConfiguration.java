package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Existing CHALLENGE transport contracts only; no gameplay or serialization changes. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiGameplayConfiguration {
    private static final Set<String> ACTIONS = Set.of("create", "openQuestion", "currentQuestion", "startAnswering",
            "answer", "answerResult", "stop", "abandon", "result");

    @Bean
    OperationCustomizer gameplayDocumentation() {
        return (operation, handler) -> {
            String action = handler.getMethod().getName();
            if (!handler.getBeanType().getSimpleName().equals("GameSessionController") || !ACTIONS.contains(action)) return operation;
            boolean create = action.equals("create");
            String summary = switch (action) {
                case "create" -> "Create a CHALLENGE with saved rules and timing";
                case "openQuestion" -> "Open the next saved question for presentation";
                case "currentQuestion" -> "Reload the known session's current question";
                case "startAnswering" -> "Start answering the presented question";
                case "answer" -> "Submit one final answer";
                case "answerResult" -> "Read an owned final answer and explanation";
                case "stop" -> "Stop and keep the reached score";
                case "abandon" -> "Abandon an active run for the guaranteed score";
                case "result" -> "Read the owned terminal session result";
                default -> throw new IllegalStateException("Gameplay handler needs documentation");
            };
            String detail = switch (action) {
                case "create" -> "Creates CHALLENGE only, freezes the active immutable rule version, timing and question selection. "
                        + "timerEnabled omitted or null uses that rule's default, not a universal true default. Unsupported timing is rejected. "
                        + "One active run per player. Save sessionId: no standalone active-session discovery endpoint is implemented. "
                        + "The same owned create requestId with equivalent resolved timing returns the same metadata and 201, even after completion; "
                        + "changed timing returns REQUEST_ID_CONFLICT. Replay resolves omitted timing against the original saved rule. "
                        + "Flow: obtain accessToken via guest/login/OTP (auth endpoints require CSRF), create, open-question 1, "
                        + "start-answering, answers, then open the next number or read result. Reload with the saved sessionId/current-question. "
                        + "Practice is not implemented. Final frontend OpenAPI export is not yet completed (F41.9).";
                case "openQuestion" -> "Open question 1 from CREATED or the next question from BETWEEN_QUESTIONS. "
                        + "Uses the saved question/version, never a new selection. PRESENTING has a bounded presentationExpiresAt for both timing modes. "
                        + "Repeated commands for the same current question can return its current phase without restarting presentation or deadlines. "
                        + "A future/wrong number or terminal run conflicts. Only question text and displayed A-D options are revealed.";
                case "currentQuestion" -> "Requires the already known sessionId; this is not an active-run lookup. "
                        + "Successful GET may persist due lifecycle transitions: presentation expiry activates answering at presentationExpiresAt; "
                        + "a timed answer deadline finalizes TIMEOUT, and between-question inactivity finalizes INACTIVITY. "
                        + "Reload never restarts or extends saved deadlines. Untimed QUESTION_ACTIVE keeps expiresAt:null indefinitely, "
                        + "without answer timeout or between-question inactivity; use abandon to release the run. "
                        + "CREATED has null question/timing fields; later phases can retain the last opened question, including FINISHED. "
                        + "Current lifeline state is included: used is per run, while outcomes are scoped to the displayed question; see the Lifelines operations for replay and audio windows.";
                case "startAnswering" -> "Explicitly activate the matching presented question early, or return the matching already-active question without restarting time. "
                        + "After presentation expiry activation uses the saved presentation deadline, not request arrival. "
                        + "Timed answering sets expiresAt from the saved tier duration; untimed answering sets expiresAt:null. "
                        + "Both modes retain answerStartedAt for server-measured duration. Future/wrong numbers or terminal runs conflict.";
                case "answer" -> "Submit a displayed uppercase A-D label for the current QUESTION_ACTIVE question. "
                        + "PRESENTING activates only when its presentation deadline has elapsed; otherwise submission conflicts. "
                        + "Timed answers reject at exactly expiresAt and later with GAME_ANSWER_EXPIRED; rejected commands commit no timeout. "
                        + "Use successful current-question or answer-result reload to reconcile due timeout. Untimed answers have no deadline. "
                        + "An eliminated option is rejected. Correct non-final answers move to BETWEEN_QUESTIONS; "
                        + "a correct last answer wins, while wrong answers finish LOST at the reached guaranteed score. "
                        + "Only after finalization are correctOption and explanation revealed. No client scoring, clock or excludedOptions are accepted.";
                case "answerResult" -> "Read only a persisted final answer for questionNumber 1..100, including TIMEOUT. "
                        + "Reconciles due lifecycle transitions before lookup; GAME_ANSWER_NOT_FOUND returns 404 without revealing an unanswered/future answer "
                        + "and rolls back reconciliation when no requested answer exists. TIMEOUT has selectedOption:null; "
                        + "answeredAt is the effective deadline and may precede the processing time. Historical answer phase/score are the saved answer snapshot.";
                case "stop" -> "Allowed after reconciliation in QUESTION_ACTIVE before any answer deadline or BETWEEN_QUESTIONS before inactivity expiry. "
                        + "Finishes STOPPED, pays the reached score, preserves guaranteedScore, releases the active run and never awards a win. "
                        + "No answer is recorded. Stopping before the first answer pays zero. CREATED/PRESENTING/FINISHED conflict.";
                case "abandon" -> "Available in any still-active phase after reconciliation, including CREATED and an indefinitely waiting untimed question. "
                        + "Finishes ABANDONED, pays only the reached guaranteedScore, releases the active run and never awards a win. "
                        + "A run already finished by answer, timeout or inactivity conflicts. No answer or explanation is revealed by this response.";
                case "result" -> "Reconciles due transitions, then returns terminal WON/LOST/INACTIVITY/STOPPED/ABANDONED metadata. "
                        + "A still-active run returns GAME_SESSION_STATE_CONFLICT, not a fabricated empty result. "
                        + "Only WON has won:true; timing and original ruleSetId remain saved. No question bank, answers or explanations are included.";
                default -> throw new IllegalStateException("Gameplay handler needs documentation");
            };
            operation.setSummary(summary);
            operation.setDescription(detail + " Requires a guest or account Bearer, matching current persisted identity, active account when linked, "
                    + "and an active owned authentication family. Ownership is checked before replay; foreign/missing game IDs return GAME_SESSION_NOT_FOUND. "
                    + "No refresh cookie or CSRF is required on these /api/game-sessions routes. "
                    + (operation.getRequestBody() == null || create ? "" : "Use a new requestId for each intent. A matching action/question/option in the session's shared command namespace returns the original receipt, "
                        + "even if the run has advanced; changed payload/action returns REQUEST_ID_CONFLICT. Timing cannot be changed after creation. "
                        + "Open/start receipts keep their original phase/timestamps and null lifeline fields; use current-question for current state. "));
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            if (operation.getRequestBody() != null) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Strict JSON object. Unknown/duplicate fields, trailing roots, string/fractional question numbers "
                        + "and coerced boolean/string values are rejected. Required fields cannot be null. Client timestamps and timing changes are not accepted.");
            }
            var success = operation.getResponses().get("200");
            if (success == null) throw new IllegalStateException("Concrete gameplay response must be generated");
            success.setDescription(summary + (create ? ". Returns 201 for both first creation and matching replay." : ". Returns 200, including matching command replay where applicable."));
            headers(success);
            if (!create) success.getHeaders().get("Cache-Control").setDescription("Successful response uses Cache-Control: no-store.");
            var responses = new ApiResponses().addApiResponse(create ? "201" : "200", success);
            failures(responses, ErrorCode.INVALID_TOKEN, ErrorCode.UNAUTHENTICATED, ErrorCode.FORBIDDEN,
                    ErrorCode.INVALID_REQUEST, ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INTERNAL_ERROR);
            if (operation.getRequestBody() != null) failures(responses, ErrorCode.VALIDATION_ERROR);
            if (operation.getRequestBody() != null) failures(responses, ErrorCode.UNSUPPORTED_MEDIA_TYPE, ErrorCode.REQUEST_ID_CONFLICT);
            if (create) {
                failures(responses, ErrorCode.GAME_TIMER_NOT_SUPPORTED, ErrorCode.ACTIVE_GAME_SESSION_EXISTS,
                        ErrorCode.GAME_RULE_UNAVAILABLE, ErrorCode.GAME_RULE_NOT_FOUND, ErrorCode.INSUFFICIENT_QUESTIONS,
                        ErrorCode.QUESTION_SELECTION_UNAVAILABLE);
            } else {
                failures(responses, ErrorCode.GAME_SESSION_NOT_FOUND);
                if (!action.equals("currentQuestion") && !action.equals("answerResult")) failures(responses, ErrorCode.GAME_SESSION_STATE_CONFLICT);
                if (action.equals("answerResult")) failures(responses, ErrorCode.GAME_ANSWER_NOT_FOUND);
                if (action.equals("answer")) failures(responses, ErrorCode.GAME_ANSWER_EXPIRED, ErrorCode.GAME_OPTION_ELIMINATED);
            }
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OperationCustomizer playerRuleDocumentation() {
        return (operation, handler) -> {
            if (!handler.getBeanType().getSimpleName().equals("PlayerGameRuleController")) return operation;
            String action = handler.getMethod().getName();
            boolean preview = action.equals("currentRules");
            boolean availability = action.equals("lifelines");
            operation.setSummary(preview ? "Preview the current CHALLENGE rules" : availability
                    ? "Reload owned lifeline eligibility" : "Read the owned session's saved rules");
            operation.setDescription((preview
                    ? "Read the current activation before creating a game. Startup provisions the fixed 15-level virtual-points preset; "
                        + "admin create/activate are disabled. Preview is not a reservation: creation freezes its own ruleSetId. "
                    : availability
                    ? "Reconciles due presentation, timed-answer timeout and between-question inactivity exactly as current-question. "
                        + "Returns current per-run used/unlocked/eligible flags, not command receipts or advice. "
                        + "For the fixed rule ASK_EXPERTS unlocks after five correct answers and is eligible while answering question6 onward. "
                        + "Legacy saved rules unlock all four lifelines from question1. Used lifelines stay ineligible across reload. "
                        + "Eligibility covers phase, usage and unlock only; phone/experts still require approved matching content on first use "
                        + "and can return GAME_LIFELINE_CONTENT_UNAVAILABLE without consuming a use. No advice is generated or reserved here. "
                        + "Timed expiry is exclusive, including exactly expiresAt; untimed active questions retain expiresAt:null indefinitely. "
                    : "Read the immutable rule version referenced by this owned session, including completed and legacy games. "
                        + "Never substitutes today's activation. Does not reconcile the game or change its timing. ")
                    + "Rules include ladder totals, safety milestones, timer defaults/durations, payout bases and four once-per-run lifelines. "
                    + "LEVEL_TOTAL replaces the score with the reached level (never sums levels); guarantees require a correct answer at that milestone. "
                    + "STOPPED keeps CURRENT_SCORE on an unanswered active question or between questions; wrong answer, TIMEOUT, ABANDONED and INACTIVITY pay GUARANTEED_SCORE. "
                    + "Only a correct final answer wins. Deadline extensions (phone30/expert60 seconds) apply only to timed games. "
                    + "Requires guest/account Bearer, current persisted identity, active linked account and active owned authentication family. "
                    + "Foreign/missing session IDs return GAME_SESSION_NOT_FOUND. No refresh cookie or CSRF is required. "
                    + "No question, answer key, explanation, advisor content or credentials are returned. Success uses Cache-Control: no-store.");
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            var success = operation.getResponses().get("200");
            success.setDescription("Current authorized metadata in ApiResponse; no-store.");
            headers(success);
            var responses = new ApiResponses().addApiResponse("200", success);
            failures(responses, ErrorCode.INVALID_TOKEN, ErrorCode.UNAUTHENTICATED, ErrorCode.FORBIDDEN,
                    ErrorCode.INVALID_REQUEST, ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INTERNAL_ERROR);
            if (preview) failures(responses, ErrorCode.GAME_RULE_UNAVAILABLE, ErrorCode.GAME_RULE_NOT_FOUND);
            else failures(responses, ErrorCode.GAME_SESSION_NOT_FOUND);
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer playerRuleSchemas() {
        return api -> {
            var schemas = api.getComponents().getSchemas();
            for (String name : List.of("PlayerGameRulesResponse", "PayoutRules", "LifelineRule",
                    "GameLifelineAvailabilityResponse", "LifelineState")) {
                Schema<?> schema = schemas.get(name);
                schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
            }
            schemas.get("PlayerGameRulesResponse").setDescription("Safe current preview or original owned-session rules. "
                    + "Use rules.ruleSetId to correlate with creation/current-question; old rules retain their original ladder/timing.");
            schemas.get("PayoutRules").setDescription("Virtual points only. LEVEL_TOTAL is the level's total, not additive. "
                    + "CURRENT_SCORE is the last correctly reached score; GUARANTEED_SCORE is the last correctly passed safety milestone or zero.");
            schemas.get("LifelineRule").setDescription("One use per run. unlockQuestionNumber is6 for fixed-rule experts and1 otherwise. "
                    + "timedExtensionSeconds is applied on successful first use only in timed play. advisorCount: phone1, experts3, others0. "
                    + "The backend selects advisor identities; clients cannot choose them. Outcomes and option mappings persist across retry/reload.");
            Schema<?> availability = schemas.get("GameLifelineAvailabilityResponse");
            availability.setDescription("Authorized server snapshot after lifecycle reconciliation, never an advisor-content reservation.");
            nullable(availability, "questionNumber", "Null before the first question is opened.");
            nullable(availability, "expiresAt", "Saved timed answer deadline; null before activation and throughout untimed answering. "
                    + "Can retain the final timed deadline after completion.");
            schemas.get("LifelineState").setDescription("used is per run; unlocked is permanent progress eligibility "
                    + "(experts unlock upon correctly passing q5 in the fixed preset). eligible requires an active answering phase, "
                    + "unlocked and unused. It does not guarantee approved advice exists or replace the server's first-use validation. "
                    + "Audio and old accepted-receipt replay retain their existing separate rules.");
        };
    }

    @Bean
    OpenApiCustomizer gameplaySchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("GameSessionCreateRequest", "GameQuestionCommandRequest", "GameAnswerRequest", "GameExitRequest")) {
                Schema<?> request = schemas.get(name);
                request.setAdditionalProperties(false);
                request.getProperties().get("requestId").setDescription("Client-generated UUID for retry/replay; use a new value for a new intent. Not an authentication credential.");
                request.getProperties().get("requestId").setExample("00000000-0000-4000-8000-000000000001");
            }
            Schema<?> create = schemas.get("GameSessionCreateRequest");
            create.setRequired(List.of("requestId"));
            nullable(create, "timerEnabled", "Omitted or null resolves against the saved rule default. Fixed for the entire run; no universal true default.");
            for (String name : List.of("GameSessionCreatedResponse", "GamePresentationResponse", "GameQuestionResponse", "GameAnswerResponse", "GameSessionResultResponse")) {
                Schema<?> response = schemas.get(name);
                response.setRequired(new ArrayList<>(response.getProperties().keySet()));
            }
            Schema<?> presentation = schemas.get("GamePresentationResponse");
            presentation.setDescription("Current saved phase on GET, or original command receipt on open/start. Fields remain present even when null. "
                    + "CREATED has no question; later phases may retain the last opened question. See Lifelines for persisted outcomes, replay and bounded audio windows.");
            for (String field : List.of("questionNumber", "presentedAt", "presentationExpiresAt", "answerStartedAt", "expiresAt", "question", "fiftyFifty", "audience", "phoneFriend", "expertPanel")) {
                nullable(presentation, field, switch (field) {
                    case "expiresAt" -> "Null before answering and throughout untimed play. Timed expiry is exclusive: answering at exactly expiresAt is rejected. Reload never restarts it.";
                    case "answerStartedAt" -> "Null before activation; server time retained in both timing modes.";
                    case "question" -> "Null before the first open. Only the currently opened text/options, never a correct answer or explanation.";
                    case "fiftyFifty", "audience", "phoneFriend", "expertPanel" -> "Null on original open/start command receipts. GET returns current persisted lifeline state scoped to the displayed question; see Lifelines for details.";
                    default -> "Null before first presentation; saved values may remain after answering or completion.";
                });
            }
            Schema<?> question = schemas.get("GameQuestionResponse");
            question.setDescription("Safe opened question only. Display labels A-D map to optionA-optionD; no internal ID, correct answer or explanation.");
            question.getProperties().get("questionText").setExample("Synthetic example question");
            for (String label : List.of("A", "B", "C", "D")) question.getProperties().get("option" + label).setExample("Example option " + label);
            Schema<?> answer = schemas.get("GameAnswerResponse");
            nullable(answer, "selectedOption", "Displayed uppercase A-D label; null only for persisted TIMEOUT.");
            nullable(answer, "expiresAt", "Saved timed deadline; null for untimed answers.");
            answer.getProperties().get("correctOption").setDescription("Revealed uppercase A-D label only for this owned finalized answer.");
            answer.getProperties().get("explanation").setDescription("Revealed explanation from the saved question version; unavailable before finalization.");
            answer.getProperties().get("answeredAt").setDescription("Server answer time; effective deadline for TIMEOUT, not necessarily background processing time.");
            answer.getProperties().get("phase").setDescription("Saved resulting phase at finalization, not necessarily the current session phase on later retrieval.");
            Schema<?> result = schemas.get("GameSessionResultResponse");
            nullable(result, "questionNumber", "Null when abandoned before opening question 1; otherwise the last opened question number.");
            nullable(result, "lastAnsweredAt", "Null if no answer has finalized, including a stop or abandonment before answering.");
            result.getProperties().get("score").setDescription("Terminal payout: reached score for STOPPED/WON; reached guarantee for LOST/INACTIVITY/ABANDONED.");
            result.getProperties().get("won").setDescription("True only for WON, never for voluntary stop or abandonment.");
        };
    }

    private void nullable(Schema<?> parent, String field, String description) {
        Schema<?> original = parent.getProperties().get(field);
        var nullable = new Schema<>().anyOf(List.of(original, new Schema<>().types(Set.of("null")))).description(description);
        parent.getProperties().put(field, nullable);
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
                headers(failure);
                failure.addExtension("x-error-codes", new ArrayList<String>());
                return failure;
            });
            @SuppressWarnings("unchecked")
            var names = (List<String>) response.getExtensions().get("x-error-codes");
            if (!names.contains(code.name())) {
                names.add(code.name());
                response.setDescription(response.getDescription() + code.name() + ": " + code.getMessage() + ". ");
            }
        }
    }
}

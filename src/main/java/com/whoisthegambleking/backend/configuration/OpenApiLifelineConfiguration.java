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
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Documents persisted lifelines and bounded audio capabilities; no gameplay or storage changes. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiLifelineConfiguration {
    @Bean
    OperationCustomizer lifelineDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            String action = handler.getMethod().getName();
            boolean fifty = controller.equals("GameSessionController") && action.equals("fiftyFifty");
            boolean audience = controller.equals("GameSessionController") && action.equals("askAudience");
            boolean phone = controller.equals("PhoneFriendController");
            boolean experts = controller.equals("ExpertPanelController");
            if (!fifty && !audience && !phone && !experts) return operation;
            boolean audio = action.equals("audio");
            String summary;
            String detail;
            if (audio) {
                summary = phone ? "Get a playback URL for the saved phone suggestion" : "Get a playback URL for one saved expert position";
                detail = "GET returns ApiResponse JSON containing url, headers (a map of string arrays) and expiresAt, not MP3 bytes or a redirect. "
                        + "Use a separate GET to that external URL with its returned required headers where the client permits them; "
                        + "browser-managed Host is not a header to set manually. Never forward the application Bearer, cookies or CSRF to storage. "
                        + "The external response/errors/CORS belong to storage and are not backend ApiResponse or application security. "
                        + "Requires a persisted use for this current question in an active QUESTION_ACTIVE run. "
                        + (experts ? "position is 1..3 and selects the same frozen experts array order; questionNumber is 1..100. " : "questionNumber is 1..100. ")
                        + "Only the exact saved response's currently published APPROVED asset, APPROVED text, enabled advisor and configured storage location qualify; "
                        + "no substitute response, historical approval or fallback audio is selected. Missing/disabled/unpublished audio returns AUDIO_ASSET_STATE_CONFLICT; "
                        + "the saved advice text and consumed lifeline remain unchanged. Missing storage adapter/signing failure returns AUDIO_STORAGE_UNAVAILABLE. "
                        + "Playback is capped at the earliest of usedAt + configured previewUrlTtl (default 60 seconds), current authentication-family expiry, "
                        + "and current answer deadline for timed play. Untimed playback is still bounded and never creates an answer deadline. "
                        + "Less than 2 whole seconds remaining returns AUDIO_PLAYBACK_EXPIRED; actual signed expiry may be earlier than the cap. "
                        + "Reissuing a URL never renews the fixed usedAt window, extends gameplay or consumes another use. "
                        + "A later timed lifeline may extend the current answer deadline, but cannot move the usedAt/TTL or family caps. "
                        + "The server signs without remote object I/O; actual browser/R2 transport acceptance is NOT YET VERIFIED.";
            } else {
                summary = fifty ? "Eliminate two wrong options once per run"
                        : audience ? "Save an audience poll once per run"
                        : phone ? "Save one approved phone suggestion once per run" : "Save an approved three-expert panel once per run";
                detail = "First use requires the matching current question in QUESTION_ACTIVE; PRESENTING can activate only once its bounded presentation expires. "
                        + "Timed use rejects at exactly expiresAt or later with GAME_ANSWER_EXPIRED, before any extension; rejected use commits no timeout or partial activation. "
                        + "Untimed use has no answer deadline. Each lifeline is consumed once per session, not once per question. "
                        + "Authorize before replay. The same requestId/action/questionNumber in the session's shared command namespace returns the original persisted outcome "
                        + "even after the run advances or finishes; changed action/number returns REQUEST_ID_CONFLICT. "
                        + "A new requestId after consumption returns GAME_LIFELINE_ALREADY_USED when the question/window otherwise permits use. "
                        + "Retry/reload never rerolls an accepted outcome or repeats a deadline extension. "
                        + (fifty ? "Persist exactly two distinct wrong A-D labels in stable label order, retaining the correct and one wrong option. "
                                + "Labels map directly to the saved question's optionA-optionD. Eliminated answers are rejected. No deadline extension. "
                                + "After a previous audience poll, current-question projects that original poll onto the survivors; original audience replay stays unchanged."
                        : audience ? "Persist integer A-D percentages totaling 100, with the correct option uniquely highest. "
                                + "If 50:50 already applied to this question, eliminated labels receive 0 and the correct share is at least 51. "
                                + "If 50:50 is used later, current-question deterministically renormalizes the original surviving shares, rounding the correct share upward, "
                                + "while this POST's replay retains the original percentages and captured eliminations. No deadline extension."
                        : phone ? "Correctness policy by saved tier is 95%/85%/70%; a wrong suggestion is chosen only among options still available at acceptance. "
                                + "Requires an enabled advisor's APPROVED text matching this exact saved question version, PHONE_A_FRIEND role and chosen option. "
                                + "Missing suitable text returns GAME_LIFELINE_CONTENT_UNAVAILABLE without consumption or extension; never auto-approve or substitute another option. "
                                + "Successful first use adds exactly 30 seconds to the existing timed deadline, not to arrival time; untimed expiresAt remains null. "
                                + "Optional audio is requested separately and is not required to accept approved text."
                        : "For the saved fixed CHALLENGE_CLASSIC_V1 rule, first use unlocks at question 6 after correctly answering question 5. "
                                + "Earlier first use returns GAME_LIFELINE_LOCKED (409) without consuming, drawing content or extending a deadline. "
                                + "Legacy saved rules retain their original eligibility, and accepted receipts replay before this unlock check. "
                                + "Tier 1 has three correct suggestions; tier 2 exactly two correct and one wrong; tier 3 each independently has 65% correctness. "
                                + "Wrong suggestions respect options available at acceptance. Exactly three distinct enabled advisors provide APPROVED ASK_EXPERTS text "
                                + "matching the exact question version and each chosen option, atomically in frozen panel order. "
                                + "If any suitable member is missing, GAME_LIFELINE_CONTENT_UNAVAILABLE consumes nothing and extends nothing. "
                                + "Successful first use adds exactly 60 seconds to the existing timed deadline; untimed expiresAt remains null. "
                                + "Optional audio is requested separately by 1-based panel position.")
                        + " Use GET current-question for current state: used remains true across the run, while eliminations/percentages/advice are scoped to the displayed saved question. "
                        + "On later questions maps/lists are empty and suggestion/panel is null. Original phone/expert text and suggestions are immutable, "
                        + "including after later disable or later 50:50; they are not regenerated or rewritten. No correctness flag, answer key or explanation is returned.";
            }
            operation.setSummary(summary);
            operation.setDescription(detail + " Requires a guest or account Bearer matching current persisted identity, an active owned authentication family "
                    + "and an active account when linked. Missing/foreign sessions return GAME_SESSION_NOT_FOUND before replay or signing. "
                    + "No refresh cookie or CSRF is required on these routes. Local contract/export checks are defined in F41.9; browser/external acceptance is NOT YET DONE.");
            operation.setSecurity(List.of(new SecurityRequirement().addList("bearerAuth")));
            if (!audio) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Strict GameQuestionCommandRequest: required non-null requestId UUID and integer questionNumber 1..100. "
                        + "Reject unknown/duplicate fields, trailing roots and coercion; no client options, advisor selection, clocks or timerEnabled.");
            }
            if (operation.getParameters() != null) for (var parameter : operation.getParameters()) {
                if (parameter.getName().equals("questionNumber") || parameter.getName().equals("position")) {
                    parameter.getSchema().minimum(BigDecimal.ONE).maximum(BigDecimal.valueOf(parameter.getName().equals("position") ? 3 : 100));
                }
            }
            var success = operation.getResponses().get("200");
            if (success == null) throw new IllegalStateException("Concrete lifeline response must be generated");
            success.setDescription(summary + (audio ? ". JSON capability only; expiresAt is the actual signed expiry. Cache-Control: no-store." : ". Returns 200 for first acceptance and matching replay. Cache-Control: no-store."));
            headers(success);
            var responses = new ApiResponses().addApiResponse("200", success);
            failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.UNAUTHENTICATED, ErrorCode.INVALID_TOKEN,
                    ErrorCode.FORBIDDEN, ErrorCode.GAME_SESSION_NOT_FOUND, ErrorCode.GAME_SESSION_STATE_CONFLICT,
                    ErrorCode.CONCURRENT_MODIFICATION, ErrorCode.INTERNAL_ERROR);
            if (audio) {
                failures(responses, ErrorCode.AUDIO_ASSET_STATE_CONFLICT, ErrorCode.AUDIO_PLAYBACK_EXPIRED,
                        ErrorCode.AUDIO_UPLOAD_CONFLICT, ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
            } else {
                failures(responses, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE,
                        ErrorCode.REQUEST_ID_CONFLICT, ErrorCode.GAME_LIFELINE_ALREADY_USED, ErrorCode.GAME_ANSWER_EXPIRED);
                if (phone || experts) failures(responses, ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
                if (experts) failures(responses, ErrorCode.GAME_LIFELINE_LOCKED);
            }
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer lifelineSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("FiftyFiftyResponse", "AudienceResponse", "PhoneFriendResponse", "ExpertPanelResponse",
                    "ExpertSuggestionResponse", "FiftyFiftyStateResponse", "AudienceStateResponse", "PhoneFriendStateResponse",
                    "ExpertPanelStateResponse", "AudioPresignedRequestResponse")) {
                Schema<?> schema = schemas.get(name);
                schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
                if (schema.getProperties().containsKey("questionVersionId")) schema.getProperties().get("questionVersionId")
                        .setDescription("Exact saved question-version identity for applying this outcome; not an answer key or a current catalog lookup.");
                if (schema.getProperties().containsKey("used")) schema.getProperties().get("used")
                        .setDescription("Consumption anywhere in this run, even when outcome fields are empty/null on a later question.");
            }
            Schema<?> fifty = schemas.get("FiftyFiftyResponse");
            fifty.addProperty("eliminatedOptions", eliminations(false));
            schemas.get("FiftyFiftyStateResponse").addProperty("eliminatedOptions", eliminations(true));
            Schema<?> audience = schemas.get("AudienceResponse");
            audience.addProperty("eliminatedOptions", eliminations(true));
            audience.addProperty("percentages", percentages(false));
            schemas.get("AudienceStateResponse").addProperty("percentages", percentages(true));
            schemas.get("AudienceStateResponse").setDescription("Current-question poll projection; empty if unused or the poll belongs to another saved question. Original POST replay is unchanged.");
            for (String name : List.of("PhoneFriendResponse", "ExpertPanelResponse")) {
                Schema<?> response = schemas.get(name);
                nullable(response, "expiresAt", "Original answer deadline after this lifeline's timed extension; null for untimed. "
                        + "Not an audio expiry. A later lifeline may extend the current deadline without changing this receipt.");
            }
            for (String name : List.of("PhoneFriendResponse", "ExpertSuggestionResponse")) {
                Schema<?> suggestion = schemas.get(name);
                suggestion.getProperties().get("suggestedOption").setPattern("^[A-D]$");
                suggestion.getProperties().get("suggestedOption").setDescription("Displayed saved A-D option at acceptance; advice is not a correctness guarantee and is not rewritten after later 50:50.");
                suggestion.getProperties().get("contentText").setDescription("Immutable approved text for this exact question version/role/suggested option; later disable preserves accepted text.");
                suggestion.getProperties().get("contentText").setExample("Synthetic advisor suggestion");
            }
            Schema<?> experts = schemas.get("ExpertPanelResponse");
            experts.getProperties().get("experts").setMinItems(3);
            experts.getProperties().get("experts").setMaxItems(3);
            experts.getProperties().get("experts").setDescription("Exactly three distinct advisors in frozen array order; audio position 1..3 uses this order, not advisor ID sorting.");
            nullable(schemas.get("PhoneFriendStateResponse"), "suggestion", "Null when unused or when the accepted suggestion belongs to a different question; used can still be true.");
            nullable(schemas.get("ExpertPanelStateResponse"), "panel", "Null when unused or when the accepted panel belongs to a different question; used can still be true.");
            Schema<?> signed = schemas.get("AudioPresignedRequestResponse");
            signed.setDescription("External presigned request metadata, not file bytes. The operation defines the storage HTTP method and eligibility/window. Never forward application credentials.");
            signed.getProperties().get("url").setDescription("Sensitive short-lived external URL; use only for the operation's storage request. Never log or persist it.");
            signed.getProperties().get("url").setExample("https://audio.example.invalid/placeholder");
            signed.getProperties().get("headers").setDescription("Required external request headers as name -> list of string values, possibly empty. Browser-managed headers such as Host are supplied by the browser.");
            signed.getProperties().get("expiresAt").setDescription("Actual absolute signed expiry; may be earlier than the operation's cap. Requesting again does not necessarily renew the allowed window.");
        };
    }

    private Schema<?> eliminations(boolean allowEmpty) {
        var labels = new Schema<>().types(Set.of("array")).items(new Schema<>().types(Set.of("string")).pattern("^[A-D]$"))
                .minItems(2).maxItems(2).uniqueItems(true).description("Exactly two distinct eliminated wrong labels in A-D order for the identified question.");
        return allowEmpty ? new Schema<>().anyOf(List.of(labels, new Schema<>().types(Set.of("array")).maxItems(0)))
                .description("Empty or exactly two saved eliminated A-D labels. Current state is scoped to the displayed question; receipts retain captured eliminations.") : labels;
    }

    private Schema<?> percentages(boolean allowEmpty) {
        var poll = new Schema<>().types(Set.of("object")).additionalProperties(false).required(List.of("A", "B", "C", "D"));
        for (String label : List.of("A", "B", "C", "D")) poll.addProperty(label, new Schema<>().types(Set.of("integer"))
                .format("int32").minimum(BigDecimal.ZERO).maximum(BigDecimal.valueOf(100)));
        poll.setDescription("A-D integer percentages total 100; correct share uniquely highest, at least 51 after 50:50; removed labels are zero. No explicit answer key is returned.");
        return allowEmpty ? new Schema<>().anyOf(List.of(poll, new Schema<>().types(Set.of("object")).maxProperties(0)))
                .description("Empty when unused/not this question, otherwise the current deterministic A-D projection of the saved poll.") : poll;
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

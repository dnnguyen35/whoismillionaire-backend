package com.whoisthegambleking.backend.configuration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.method.HandlerMethod;

/** Documentation only. Runtime authorization and JSON serialization remain in their existing layers. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiConfiguration {
    @Bean
    OpenAPI applicationOpenApi(BuildProperties build, AuthCookies cookies) {
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(PlayerPrincipal.class, Authentication.class,
                CsrfToken.class, HttpServletRequest.class, HttpServletResponse.class);
        return new OpenAPI()
                .info(new Info().title("Gambleking Backend API").version(build.getVersion())
                        .description("Virtual-points CHALLENGE knowledge game API. Operations retain current role, ownership and session checks. "
                                + "Unsafe authentication operations require masked CSRF bootstrap and matching browser cookies, even with Bearer. "
                                + "Existing application operations are documented. The local JSON export is target/openapi.json; browser/external acceptance is NOT YET VERIFIED. Practice is skipped."))
                .servers(List.of(new Server().url("/")))
                .tags(List.of(
                        tag("Authentication", "CSRF bootstrap, guest access, login and email OTP registration or upgrade."),
                        tag("Account Lifecycle", "Refresh rotation, sessions, logout and password lifecycle."),
                        tag("Player Profile", "Owned display profile and avatar options."),
                        tag("Challenge", "Saved rules and timing, presentation, answers and final results."),
                        tag("Lifelines", "Four persisted lifelines and owned optional audio playback."),
                        tag("Categories", "Public question-category selection metadata."),
                        tag("History and Achievements", "Owned completed games and personal summaries."),
                        tag("Leaderboard", "Eligible best PLAYER results, separated by rule and timing."),
                        tag("Question Reports", "Owned submissions and safe report views."),
                        tag("Admin Accounts", "ADMIN account locking and current authorization checks."),
                        tag("Admin Questions", "ADMIN catalog, import preview or commit, versions and status."),
                        tag("Admin Game Rules", "ADMIN historical rule reads; rule creation/activation are disabled and application-managed."),
                        tag("Admin Advisors", "ADMIN advisor profiles and approved version-specific content."),
                        tag("Admin Audio", "ADMIN private uploads, review, publication and staging cleanup."),
                        tag("Admin Question Reports", "ADMIN historical report detail and revision-checked moderation."),
                        tag("Admin Statistics", "ADMIN event counts across saved activity, separated by timing.")))
                .components(new Components()
                        .addSecuritySchemes("bearerAuth", new SecurityScheme().type(SecurityScheme.Type.HTTP)
                                .scheme("bearer").bearerFormat("JWT")
                                .description("HS256 access token. Current persisted account, family, role and ownership checks still apply."))
                        .addSecuritySchemes("csrfHeader", new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER).name("X-CSRF-TOKEN")
                                .description("Masked data.token from GET /api/auth/csrf, sent with its matching HttpOnly browser cookie. "
                                        + "Bootstrap again after operations that clear CSRF. Required mechanisms are combined with AND per operation."))
                        .addSecuritySchemes("csrfCookie", cookie(cookies.csrfName(), "csrf"))
                        .addSecuritySchemes("refreshCookie", cookie(cookies.refreshName(), "refresh"))
                        .addSecuritySchemes("signupCookie", cookie(cookies.signupName(), "signup")));
    }

    @Bean
    OperationCustomizer applicationOperationIdentity() {
        return (operation, handler) -> {
            var declared = handler.getMethodAnnotation(Operation.class);
            String controller = handler.getBeanType().getSimpleName().replaceFirst("Controller$", "");
            operation.setOperationId(declared != null && !declared.operationId().isBlank() ? declared.operationId()
                    : Character.toLowerCase(controller.charAt(0)) + controller.substring(1) + "_" + handler.getMethod().getName());
            operation.setTags(List.of(primaryTag(handler)));
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer sharedResponseContracts() {
        return api -> {
            var components = api.getComponents();
            components.getSchemas().forEach((name, generated) -> {
                Schema<?> schema = generated;
                if (name.startsWith("ApiResponse")) {
                    schema.setRequired(List.of("data", "error", "traceId"));
                    var properties = schema.getProperties();
                    properties.put("data", name.equals("ApiResponseVoid") ? nullValue() : nullable(properties.get("data")));
                    properties.put("error", nullable(properties.get("error")));
                    properties.get("traceId").setDescription("Server-generated correlation ID matching the X-Request-ID response header.");
                    schema.setDescription("HTTP envelope. Ordinary errors have null data; import validation may return both report data and error.");
                } else if (name.startsWith("PageResponse")) {
                    schema.setRequired(List.of("content", "page", "size", "totalElements", "totalPages"));
                    schema.setDescription("Application page wrapper; content is empty on an empty tail page. Bounds and defaults are endpoint-specific.");
                    schema.getProperties().get("totalElements").setFormat("int64");
                } else if (name.equals("ApiError")) {
                    schema.setRequired(List.of("errorCode", "message", "details"));
                    schema.setDescription("Stable ErrorCode name, safe message and validation details. Status and applicable codes are endpoint-specific.");
                } else if (name.equals("ValidationDetail")) {
                    schema.setRequired(List.of("field", "message"));
                    schema.setDescription("Safe field validation detail; no submitted secret value is returned.");
                }
            });
            components.addSchemas("ApiFailure", new Schema<>().types(Set.of("object"))
                    .required(List.of("data", "error", "traceId"))
                    .addProperty("data", nullValue())
                    .addProperty("error", new Schema<>().$ref("#/components/schemas/ApiError"))
                    .addProperty("traceId", new Schema<>().types(Set.of("string")))
                    .description("Ordinary failure envelope only. Import validation can include non-null report data and uses its concrete response."));
            components.addHeaders("XRequestId", new Header().description("Server-generated correlation ID; request header values are not echoed.")
                    .schema(new Schema<>().types(Set.of("string")).format("uuid")));
            components.addHeaders("RetryAfter", new Header().description("Quota retry delay in seconds; only operations that return it document this header.")
                    .schema(new Schema<>().types(Set.of("integer")).format("int64")));
            components.addHeaders("SetCookie", new Header().description("Browser-managed cookie creation, rotation or deletion; may appear more than once. "
                            + "Names and Secure flag depend on configuration; HttpOnly, Path=/, SameSite=Lax.")
                    .schema(new Schema<>().types(Set.of("string"))));
            components.addHeaders("CacheControl", new Header().description("Cache policy actually returned by this operation; no-store is not asserted globally.")
                    .schema(new Schema<>().types(Set.of("string"))));
            components.addResponses("ApiFailure", failure("Ordinary application or security failure. Applicable HTTP status and ErrorCode are operation-specific."));
            components.addResponses("ValidationFailure", failure("Bean validation failure: VALIDATION_ERROR with field details. "
                    + "Malformed input uses INVALID_REQUEST instead; this component is not applied to every endpoint."));
        };
    }

    private Tag tag(String name, String description) { return new Tag().name(name).description(description); }

    private SecurityScheme cookie(String name, String kind) {
        return new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.COOKIE).name(name)
                .description("Browser-managed HttpOnly cookie: " + name + ". Secure configuration uses __Host-gk-" + kind
                        + "; local insecure configuration uses gk-" + kind + ". Path=/, SameSite=Lax, Secure when configured. "
                        + "Do not set Cookie headers manually in browser code or persist credentials in Swagger authorization.");
    }

    private String primaryTag(HandlerMethod handler) {
        return switch (handler.getBeanType().getSimpleName()) {
            case "CsrfController", "GuestController", "LoginController", "RegistrationController", "GuestUpgradeController" -> "Authentication";
            case "RefreshController", "SessionManagementController", "PasswordChangeController", "PasswordRecoveryController" -> "Account Lifecycle";
            case "PlayerProfileController" -> "Player Profile";
            case "GameSessionController" -> switch (handler.getMethod().getName()) {
                case "fiftyFifty", "askAudience" -> "Lifelines";
                default -> "Challenge";
            };
            case "PlayerGameRuleController" -> handler.getMethod().getName().equals("lifelines") ? "Lifelines" : "Challenge";
            case "ExpertPanelController", "PhoneFriendController" -> "Lifelines";
            case "QuestionCategoryController" -> "Categories";
            case "GameHistoryController", "PlayerAchievementController" -> "History and Achievements";
            case "LeaderboardController" -> "Leaderboard";
            case "QuestionReportController" -> "Question Reports";
            case "AccountAdministrationController" -> "Admin Accounts";
            case "AdminQuestionController" -> "Admin Questions";
            case "AdminGameRuleController" -> "Admin Game Rules";
            case "AdminAdvisorController", "AdminAdvisorContentController" -> "Admin Advisors";
            case "AdminAudioController", "AdminAudioReviewController" -> "Admin Audio";
            case "AdminQuestionReportController" -> "Admin Question Reports";
            case "AdminStatisticsController" -> "Admin Statistics";
            default -> throw new IllegalStateException("An application controller needs an OpenAPI primary tag");
        };
    }

    private Schema<?> nullable(Schema<?> schema) {
        if (schema == null) return nullValue();
        if (schema.getTypes() != null && schema.getTypes().contains("null")) return schema;
        if (schema.getAnyOf() != null && schema.getAnyOf().stream()
                .anyMatch(item -> item.getTypes() != null && item.getTypes().contains("null"))) return schema;
        return new Schema<>().anyOf(List.of(schema, nullValue()));
    }

    private Schema<?> nullValue() { return new Schema<>().types(Set.of("null")); }

    private ApiResponse failure(String description) {
        return new ApiResponse().description(description)
                .addHeaderObject("X-Request-ID", new Header().$ref("#/components/headers/XRequestId"))
                .content(new Content().addMediaType("application/json", new MediaType()
                        .schema(new Schema<>().$ref("#/components/schemas/ApiFailure"))));
    }
}

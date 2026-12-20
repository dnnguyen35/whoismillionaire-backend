package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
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

/** Describes the existing authentication entry/OTP contract; never participates in authentication itself. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiAuthenticationConfiguration {
    private static final Set<String> CONTROLLERS = Set.of("CsrfController", "GuestController", "LoginController",
            "RegistrationController", "GuestUpgradeController");

    @Bean
    OperationCustomizer authenticationDocumentation(AuthCookies cookies) {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            if (!CONTROLLERS.contains(controller)) return operation;
            String action = handler.getMethod().getName();
            boolean bootstrap = controller.equals("CsrfController");
            boolean guest = controller.equals("GuestController");
            boolean login = controller.equals("LoginController");
            boolean upgrade = controller.equals("GuestUpgradeController");
            boolean signup = controller.equals("RegistrationController") || upgrade;
            boolean start = signup && (action.equals("register") || action.equals("upgrade"));
            boolean resume = signup && action.equals("resume");
            boolean resend = signup && action.equals("resend");
            boolean verify = signup && action.equals("verify");
            int status;
            String summary;
            String description;
            if (bootstrap) {
                status = 200; summary = "Bootstrap masked CSRF token";
                description = "Bootstrap in the same browser session before unsafe /api/auth/** requests. From an allowed cross-origin frontend, use credentials: include so browser cookies are stored and sent, subject to their SameSite/Secure flags. Local Swagger uses the backend origin. Copy data.token into the returned data.headerName "
                        + "and let the browser send the matching HttpOnly CSRF cookie. A new cookie is set when needed; an existing valid cookie may be reused. "
                        + "Bootstrap again after authentication operations that clear CSRF. This does not create a player or issue an access token.";
            } else if (guest) {
                status = 201; summary = "Create and authenticate a guest player";
                description = "Creates a stable player and GUEST authentication family atomically. Returns access-token metadata, sets the refresh cookie "
                        + "after commit and clears the CSRF cookie. Optional or null avatarCode selects AVATAR_01. No Bearer is required.";
            } else if (login) {
                status = 200; summary = "Sign in to an existing account";
                description = "Normalizes email and verifies the exact password without trimming or reapplying new-password creation policy. "
                        + "Wrong credentials and locked accounts both return INVALID_CREDENTIALS. On success returns a fresh ACCOUNT family/access token, "
                        + "sets refresh cookie after commit and clears CSRF. No Bearer is required.";
            } else if (start) {
                status = 202; summary = upgrade ? "Start or continue guest-upgrade OTP" : "Start or continue registration OTP";
                description = "Starts a five-minute pending email verification; account creation waits for OTP verification. "
                        + "An optional existing signup cookie for the same email continues the pending session and updates the password without resending "
                        + "or extending expiry. Retain the signup cookie: an initial mail failure can return SIGNUP_UNAVAILABLE after setting it. "
                        + "Resume using that cookie, then resend after resendAt if needed. A different pending email is rejected. "
                        + (upgrade ? "Bearer must identify the current active guest family. Its stable player/current profile are preserved on upgrade."
                        : "Nickname is normalized and optional/null avatarCode defaults to AVATAR_01. No Bearer is required.");
            } else if (resume) {
                status = 200; summary = upgrade ? "Resume the guest's pending upgrade" : "Resume pending registration";
                description = "Reads only expiresAt/resendAt using the signup cookie; returns no email, password, OTP or credentials. "
                        + "Does not extend expiry or send mail. No request body is required. There is no IP admission quota on this GET, "
                        + "but the pending-signup Redis store must be available. "
                        + (upgrade ? "The current guest Bearer must match the pending upgrade binding." : "The cookie must belong to registration, not guest upgrade.");
            } else if (resend) {
                status = 200; summary = upgrade ? "Resend the guest-upgrade OTP" : "Resend registration OTP";
                description = "Requires the pending signup cookie and CSRF. Resends the same pending code after the 60-second cooldown; "
                        + "resendAt is capped by the original five-minute expiry. Resending does not reset attempts or extend expiry. "
                        + "Cooldown or IP quota returns RATE_LIMITED with Retry-After. No request body is required. "
                        + (upgrade ? "Current guest Bearer must match the pending upgrade." : "No Bearer is required.");
            } else if (verify) {
                status = upgrade ? 200 : 201; summary = upgrade ? "Verify OTP and upgrade the guest" : "Verify OTP and register the account";
                description = "Accepts a six-digit string OTP for the pending cookie. Five wrong attempts lock the pending state; resend does not reset them. "
                        + "Completion atomically creates the account and issues an ACCOUNT family/access token, then sets refresh and clears signup/CSRF cookies. "
                        + "INVALID_SIGNUP_SESSION and SIGNUP_ALREADY_COMPLETED clear the signup cookie; other failure paths do not issue refresh credentials. "
                        + "After an already-completed retry, sign in instead of expecting token replay. "
                        + (upgrade ? "Requires the bound active guest Bearer, preserves playerId/current profile and revokes its guest families."
                        : "Creates a new player with the pending profile; no Bearer is required.");
            } else throw new IllegalStateException("An authentication handler needs an OpenAPI contract");

            operation.setSummary(summary);
            operation.setDescription(description + (bootstrap || resume ? "" : " IP admission runs before CSRF/authentication and JSON binding; "
                    + "RATE_LIMIT_UNAVAILABLE can therefore precede downstream input or token errors. Unsafe auth requires both masked CSRF header and matching cookie, even with Bearer."));
            var security = new SecurityRequirement();
            if (upgrade) security.addList("bearerAuth");
            if (!bootstrap && !resume) security.addList("csrfHeader").addList("csrfCookie");
            if (signup && !start) security.addList("signupCookie");
            operation.setSecurity(bootstrap ? List.of() : List.of(security));
            if (start) operation.addParametersItem(new Parameter().in("cookie").name(cookies.signupName()).required(false)
                    .description("Optional browser-managed pending signup cookie for continuation. Malformed/duplicate cookies are rejected; do not manually set Cookie headers in browser code.")
                    .schema(new Schema<>().types(Set.of("string")).minLength(43).maxLength(43).pattern("[A-Za-z0-9_-]{43}")));
            if (operation.getRequestBody() != null) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Strict JSON object: unknown/duplicate fields, trailing roots and numeric/boolean coercion into text are rejected. "
                        + "Missing/null required fields or constraint failures are validation errors; malformed shape/types are INVALID_REQUEST.");
            }
            var success = operation.getResponses().get("200");
            if (success == null) throw new IllegalStateException("Authentication success content must be generated from its concrete DTO");
            success.setDescription(summary + ". " + (status == 202 ? "Pending only; verification is required." : "Successful operation."));
            commonHeaders(success);
            if (bootstrap || guest || login || start || verify) success.addHeaderObject("Set-Cookie", header("SetCookie"));
            var responses = new ApiResponses().addApiResponse(Integer.toString(status), success);
            // A supplied invalid Bearer is rejected by the resource server even on otherwise public operations.
            failures(responses, ErrorCode.INVALID_TOKEN, ErrorCode.INTERNAL_ERROR);
            if (!bootstrap && !resume) failures(responses, ErrorCode.INVALID_CSRF_TOKEN, ErrorCode.RATE_LIMITED, ErrorCode.RATE_LIMIT_UNAVAILABLE);
            if (operation.getRequestBody() != null) failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
            if (login) failures(responses, ErrorCode.INVALID_CREDENTIALS);
            if (signup) {
                failures(responses, ErrorCode.INVALID_SIGNUP_SESSION, ErrorCode.FORBIDDEN, ErrorCode.SIGNUP_IN_PROGRESS,
                        ErrorCode.INVALID_SIGNUP_OTP, ErrorCode.SIGNUP_UNAVAILABLE);
                if (start) failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.REGISTRATION_CONFLICT, ErrorCode.SIGNUP_PENDING);
                if (resend) failures(responses, ErrorCode.RATE_LIMITED);
                if (verify) {
                    failures(responses, ErrorCode.REGISTRATION_CONFLICT, ErrorCode.SIGNUP_ALREADY_COMPLETED);
                    responses.get("401").addHeaderObject("Set-Cookie", header("SetCookie"));
                    responses.get("409").addHeaderObject("Set-Cookie", header("SetCookie"));
                }
                if (start) responses.get("503").addHeaderObject("Set-Cookie", header("SetCookie"));
            }
            if (upgrade) failures(responses, ErrorCode.UNAUTHENTICATED);
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer authenticationSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("GuestRequest", "LoginRequest", "RegistrationRequest", "GuestUpgradeRequest", "SignupOtpVerifyRequest")) {
                Schema<?> schema = schemas.get(name);
                schema.setAdditionalProperties(false);
                if (schema.getProperties().containsKey("email")) {
                    var email = schema.getProperties().get("email");
                    email.setDescription("Raw input cap 512 UTF-16 units. Strip and lowercase, then validate supported ASCII email of at most 254 characters; ASCII IDN labels are checked. Raw padding is accepted.");
                    email.setExample("player@example.invalid");
                }
                if (schema.getProperties().containsKey("password")) {
                    var password = schema.getProperties().get("password");
                    password.setWriteOnly(true); password.setFormat("password");
                    if (name.equals("LoginRequest")) {
                        password.setDescription("Exact password, never trimmed or normalized. Cap 256 UTF-16 units and well-formed Unicode. New-password creation minimum is not reapplied at login.");
                    } else {
                        password.setMinLength(15); password.setMaxLength(128);
                        password.setDescription("15 to 128 Unicode code points, raw cap 256 UTF-16 units; no controls/malformed Unicode, not all whitespace. Never trim or normalize the secret.");
                    }
                }
                if (schema.getProperties().containsKey("nickname")) {
                    schema.getProperties().get("nickname").setDescription("Raw cap 256 UTF-16 units. NFC and whitespace normalization yields at least 2 code points and at most 40 UTF-16 units; unsupported controls/format characters rejected.");
                    schema.getProperties().get("nickname").setExample("Quiz Player");
                }
                if (schema.getProperties().containsKey("avatarCode")) {
                    Schema<?> avatar = schema.getProperties().get("avatarCode");
                    if (avatar.getAnyOf() == null) {
                        schema.getProperties().put("avatarCode", new Schema<>().anyOf(List.of(avatar, new Schema<>().types(Set.of("null"))))
                                .description("Optional; omission or null selects AVATAR_01.")._default("AVATAR_01"));
                    }
                }
            }
            Schema<?> otpRequest = schemas.get("SignupOtpVerifyRequest");
            Schema<?> otp = otpRequest.getProperties().get("otp");
            otp.setWriteOnly(true); otp.setMinLength(6); otp.setMaxLength(6);
            otp.setDescription("Six ASCII digits as a string, including leading zeros. Use the emailed code; the example is synthetic."); otp.setExample("000000");
            required(schemas, "CsrfResponse", "token", "headerName");
            required(schemas, "AuthenticationResponse", "player", "authSessionId", "sessionExpiresAt", "accessToken", "accessTokenExpiresAt");
            required(schemas, "SignupPendingResponse", "expiresAt", "resendAt");
            required(schemas, "PlayerProfileResponse", "playerId", "nickname", "avatarCode", "createdAt", "updatedAt");
            Schema<?> csrf = schemas.get("CsrfResponse");
            csrf.getProperties().get("token").setDescription("Masked CSRF value for the header, not the raw HttpOnly cookie value.");
            csrf.getProperties().get("token").setExample("<MASKED_CSRF_TOKEN>");
            csrf.getProperties().get("headerName").setEnum(List.of("X-CSRF-TOKEN"));
            Schema<?> authentication = schemas.get("AuthenticationResponse");
            authentication.getProperties().get("accessToken").setReadOnly(true);
            authentication.getProperties().get("accessToken").setDescription("Issued JWT access token; copy to Bearer authorization. Refresh credential is only in an HttpOnly cookie, never this JSON.");
            authentication.getProperties().get("accessToken").setExample("<ACCESS_TOKEN>");
            schemas.get("SignupPendingResponse").setDescription("Pending timing only: expiresAt is the original five-minute expiry; resendAt is the earliest resend time, capped by expiry. No OTP/email/credentials are returned.");
        };
    }

    private void required(Map<String, Schema> schemas, String name, String... fields) {
        schemas.get(name).setRequired(List.of(fields));
    }

    private Header header(String name) { return new Header().$ref("#/components/headers/" + name); }

    private void commonHeaders(ApiResponse response) {
        response.addHeaderObject("X-Request-ID", header("XRequestId")).addHeaderObject("Cache-Control", header("CacheControl"));
    }

    private void failures(ApiResponses responses, ErrorCode... codes) {
        for (var code : codes) {
            String status = Integer.toString(code.getStatus().value());
            var response = responses.computeIfAbsent(status, ignored -> {
                var failure = new ApiResponse().description("").content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/ApiFailure"))));
                commonHeaders(failure); failure.addExtension("x-error-codes", new ArrayList<String>()); return failure;
            });
            @SuppressWarnings("unchecked")
            var names = (List<String>) response.getExtensions().get("x-error-codes");
            if (!names.contains(code.name())) {
                names.add(code.name()); response.setDescription(response.getDescription() + code.name() + ": " + code.getMessage() + ". ");
            }
            if (code == ErrorCode.RATE_LIMITED) response.addHeaderObject("Retry-After", header("RetryAfter"));
            if (code == ErrorCode.INVALID_CSRF_TOKEN) response.addHeaderObject("Set-Cookie", header("SetCookie"));
        }
    }
}

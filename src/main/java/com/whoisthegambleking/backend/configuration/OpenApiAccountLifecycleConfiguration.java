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

/** Documents existing account lifecycle endpoints without changing their runtime behavior. */
@Configuration(proxyBeanMethods = false)
@Profile("(dev | test) & !prod")
@ConditionalOnProperty(prefix = "springdoc.api-docs", name = "enabled", havingValue = "true")
public class OpenApiAccountLifecycleConfiguration {
    private static final Set<String> CONTROLLERS = Set.of("RefreshController", "SessionManagementController",
            "PasswordChangeController", "PasswordRecoveryController", "PlayerProfileController");

    @Bean
    OperationCustomizer accountLifecycleDocumentation() {
        return (operation, handler) -> {
            String controller = handler.getBeanType().getSimpleName();
            if (!CONTROLLERS.contains(controller)) return operation;
            String action = handler.getMethod().getName();
            boolean refresh = controller.equals("RefreshController");
            boolean sessions = controller.equals("SessionManagementController");
            boolean profile = controller.equals("PlayerProfileController");
            boolean recovery = controller.equals("PasswordRecoveryController");
            boolean change = controller.equals("PasswordChangeController");
            boolean unsafeAuth = !profile && !(sessions && action.equals("list"));
            boolean quota = refresh || recovery || change;
            boolean forgot = recovery && action.equals("forgot");
            String summary;
            String description;
            if (refresh) {
                summary = "Rotate refresh cookie and issue an access token";
                description = "Send exactly one browser-managed refresh cookie with CSRF; no Bearer is required. "
                        + "The request must have no body bytes and no query string (even an empty query is rejected). "
                        + "Rotation consumes the old credential and sets a successor cookie only after commit, without extending family expiry. "
                        + "Serialize refresh calls: reuse of a consumed credential revokes the family, returns INVALID_REFRESH_TOKEN and clears refresh. "
                        + "Missing, duplicate, malformed, expired or revoked credentials also return that generic 401 and clear refresh. "
                        + "A database failure returns 500 without writing or clearing refresh. JSON contains only accessToken and expiresAt; CSRF is not cleared on successful refresh.";
            } else if (sessions) {
                summary = switch (action) {
                    case "list" -> "List the current player's authentication sessions";
                    case "logout" -> "Revoke the current authentication session";
                    case "logoutAll" -> "Revoke all of the current player's authentication sessions";
                    case "revoke" -> "Revoke an owned authentication session";
                    default -> throw new IllegalStateException("Session handler needs documentation");
                };
                description = switch (action) {
                    case "list" -> "Requires an active current family. Includes owned active, expired and revoked families, newest createdAt then id descending. "
                            + "page is zero-based 0..100000 (default 0); size is 1..100 (default 20). current marks the Bearer's authSessionId, not refresh-cookie selection.";
                    case "logout" -> "Revokes the Bearer's current family and clears this browser's refresh and CSRF cookies. "
                            + "Repeated logout remains successful while that access JWT and identity remain valid, even if the family is already revoked.";
                    case "logoutAll" -> "Requires an active current family; revokes all owned families and clears this browser's refresh and CSRF cookies.";
                    case "revoke" -> "Requires an active current family. A missing or foreign sessionId returns SESSION_NOT_FOUND without disclosing ownership. "
                            + "An already-revoked owned target can be revoked again while the caller's family stays active. "
                            + "Clears refresh and CSRF cookies only when sessionId equals the Bearer's current family; another owned target leaves browser cookies intact.";
                    default -> throw new IllegalStateException("Session handler needs documentation");
                };
                if (!action.equals("list")) description += " No JSON body is required. Family revocation blocks refresh, but does not by itself blacklist an otherwise valid access JWT; endpoints that check current-family activity can still reject it.";
            } else if (change) {
                summary = "Change an account password";
                description = "Requires the current active ACCOUNT family and exact currentPassword. Guests are forbidden. "
                        + "Atomically changes the password, invalidates pending reset tokens and revokes all owned refresh families. "
                        + "After commit clears this browser's refresh and CSRF cookies; sign in again. Wrong currentPassword returns INVALID_CURRENT_PASSWORD. "
                        + "New-password policy is applied before identity/current-password checks; passwords are never trimmed or normalized.";
            } else if (recovery) {
                summary = forgot ? "Request a password reset email" : "Reset a password using the emailed credential";
                description = forgot
                        ? "Returns the same 202 with data:null for a valid normalized email whether unknown, locked or eligible. "
                            + "Eligible accounts invalidate older reset tokens and enqueue encrypted mail transactionally; 202 does not confirm delivery or account existence. "
                            + "The reset credential is never returned. No Bearer or refresh cookie is required."
                        : "Use the single-use secret from the reset link, not a UUID or JWT. Rejects invalid, consumed or expired tokens, including exactly expiresAt, "
                            + "with INVALID_RESET_TOKEN. Atomically changes the password, consumes outstanding reset tokens and revokes all owned refresh families. "
                            + "After commit clears this browser's refresh and CSRF cookies; sign in again. No Bearer or refresh cookie is required. "
                            + "New-password validation precedes reset-token lookup; no token replay response is provided.";
            } else {
                summary = switch (action) {
                    case "get" -> "Read the current player's profile";
                    case "update" -> "Update the current player's display profile";
                    case "avatarOptions" -> "List allowed avatar codes";
                    default -> throw new IllegalStateException("Profile handler needs documentation");
                };
                description = "Available to guest and account Bearers whose identity matches the persisted player; no player ID is accepted from the client. "
                        + "This stateless /api/players/** endpoint does not require CSRF or a refresh cookie. "
                        + (action.equals("update") ? "PATCH requires both nickname and avatarCode; omission or null does not preserve or default either field. "
                            + "Only the display profile changes; playerId and createdAt stay stable, updatedAt uses server time."
                        : action.equals("avatarOptions") ? "Returns the allowed AvatarCode strings, not image URLs or account data."
                        : "Returns playerId, nickname, avatarCode, createdAt and updatedAt; no email, credentials or account role.");
            }
            operation.setSummary(summary);
            operation.setDescription(description + (unsafeAuth ? " Bootstrap a masked CSRF token with GET /api/auth/csrf in the same browser session; send its header and let the browser send the matching cookie. Bootstrap again after CSRF is cleared." : "")
                    + (quota ? " Redis IP admission runs before CSRF, Bearer and input binding; 429/503 may precede downstream errors. Password operations share the password-reset quota." : ""));
            var security = new SecurityRequirement();
            if (!refresh && !recovery) security.addList("bearerAuth");
            if (unsafeAuth) security.addList("csrfHeader").addList("csrfCookie");
            if (refresh) security.addList("refreshCookie");
            operation.setSecurity(List.of(security));
            if (operation.getRequestBody() != null) {
                operation.getRequestBody().setRequired(true);
                operation.getRequestBody().setDescription("Strict JSON object: unknown/duplicate fields, trailing roots and coercion into strings are rejected. Required fields cannot be null.");
            }
            if (sessions && action.equals("list")) {
                for (var parameter : operation.getParameters()) {
                    if (parameter.getName().equals("page")) parameter.getSchema().minimum(java.math.BigDecimal.ZERO).maximum(java.math.BigDecimal.valueOf(100000));
                    if (parameter.getName().equals("size")) parameter.getSchema().minimum(java.math.BigDecimal.ONE).maximum(java.math.BigDecimal.valueOf(100));
                }
            }
            var success = operation.getResponses().get("200");
            if (success == null) throw new IllegalStateException("Concrete lifecycle success response must be generated");
            success.setDescription(summary + ". Successful operation.");
            headers(success);
            if (unsafeAuth && !forgot) success.addHeaderObject("Set-Cookie", header("SetCookie"));
            var responses = new ApiResponses().addApiResponse(forgot ? "202" : "200", success);
            failures(responses, ErrorCode.INVALID_TOKEN, ErrorCode.INTERNAL_ERROR);
            if (!refresh && !recovery) failures(responses, ErrorCode.UNAUTHENTICATED, ErrorCode.FORBIDDEN);
            if (unsafeAuth) failures(responses, ErrorCode.INVALID_CSRF_TOKEN);
            if (quota) failures(responses, ErrorCode.RATE_LIMITED, ErrorCode.RATE_LIMIT_UNAVAILABLE);
            if (operation.getRequestBody() != null) failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.VALIDATION_ERROR, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
            if (refresh) {
                failures(responses, ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REFRESH_TOKEN);
                responses.get("401").addHeaderObject("Set-Cookie", header("SetCookie"));
            }
            if (sessions && action.equals("list")) failures(responses, ErrorCode.INVALID_FILTER, ErrorCode.INVALID_REQUEST);
            if (sessions && action.equals("revoke")) failures(responses, ErrorCode.SESSION_NOT_FOUND, ErrorCode.INVALID_REQUEST);
            if (change) failures(responses, ErrorCode.INVALID_CURRENT_PASSWORD);
            if (recovery && !forgot) failures(responses, ErrorCode.INVALID_RESET_TOKEN);
            if (profile) failures(responses, ErrorCode.PLAYER_NOT_FOUND);
            if (!refresh && (!profile || action.equals("update"))) failures(responses, ErrorCode.CONCURRENT_MODIFICATION);
            operation.setResponses(responses);
            return operation;
        };
    }

    @Bean
    OpenApiCustomizer accountLifecycleSchemas() {
        return api -> {
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            for (String name : List.of("PasswordChangeRequest", "PasswordForgotRequest", "PasswordResetRequest", "PlayerProfileUpdateRequest")) {
                Schema<?> request = schemas.get(name);
                request.setAdditionalProperties(false);
                for (String field : List.of("currentPassword", "newPassword", "token")) {
                    Schema<?> secret = request.getProperties().get(field);
                    if (secret == null) continue;
                    secret.setWriteOnly(true);
                    if (!field.equals("token")) secret.setFormat("password");
                    secret.setDescription(field.equals("newPassword")
                            ? "15..128 Unicode code points; raw cap 256 UTF-16 units. No controls/malformed Unicode or all-whitespace password; never trim or normalize."
                            : field.equals("currentPassword") ? "Exact existing password, cap 256 UTF-16 units. New-password creation minimum is not reapplied."
                            : "Single-use canonical unpadded Base64URL secret encoding 32 random bytes (43 characters), supplied by email. Never a database ID.");
                    // Keep the raw DTO cap: JSON Schema length counts code points, not Java UTF-16 units.
                    if (field.equals("newPassword")) { secret.setMinLength(15); secret.setMaxLength(128); }
                    if (field.equals("token")) { secret.setMinLength(43); secret.setPattern("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]"); }
                }
            }
            Schema<?> forgot = schemas.get("PasswordForgotRequest");
            forgot.getProperties().get("email").setDescription("Raw cap 512 UTF-16 units; strip and lowercase, then validate supported ASCII email of at most 254 characters. Padding accepted.");
            forgot.getProperties().get("email").setExample("player@example.invalid");
            Schema<?> profile = schemas.get("PlayerProfileUpdateRequest");
            profile.getProperties().get("nickname").setDescription("Required raw input up to 256 UTF-16 units. NFC and whitespace normalization yields 2 or more code points and at most 40 UTF-16 units; unsupported controls/format characters rejected.");
            profile.getProperties().get("nickname").setExample("Quiz Player");
            profile.getProperties().get("avatarCode").setDescription("Required allowed avatar code; null is rejected, no default on update.");
            schemas.get("AccessTokenResponse").setRequired(List.of("accessToken", "expiresAt"));
            Schema<?> tokenResponse = schemas.get("AccessTokenResponse");
            tokenResponse.getProperties().get("accessToken").setReadOnly(true);
            tokenResponse.getProperties().get("accessToken").setExample("<ACCESS_TOKEN>");
            tokenResponse.getProperties().get("expiresAt").setDescription("Access JWT expiry, distinct from refresh-family expiry; absolute server time.");
            Schema<?> session = schemas.get("AuthSessionResponse");
            session.setRequired(List.of("authSessionId", "principalType", "createdAt", "expiresAt", "revokedAt", "current"));
            Schema<?> revoked = session.getProperties().get("revokedAt");
            if (revoked.getAnyOf() == null) session.getProperties().put("revokedAt", new Schema<>().anyOf(List.of(revoked, new Schema<>().types(Set.of("null")))));
            session.getProperties().get("current").setDescription("Whether authSessionId equals the current Bearer's family; does not assert activity.");
            session.getProperties().get("expiresAt").setDescription("Absolute family expiry. Null revokedAt alone does not imply the family has not expired.");
        };
    }

    private Header header(String name) { return new Header().$ref("#/components/headers/" + name); }

    private void headers(ApiResponse response) {
        response.addHeaderObject("X-Request-ID", header("XRequestId")).addHeaderObject("Cache-Control", header("CacheControl"));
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
            if (code == ErrorCode.RATE_LIMITED) response.addHeaderObject("Retry-After", header("RetryAfter"));
            if (code == ErrorCode.INVALID_CSRF_TOKEN) response.addHeaderObject("Set-Cookie", header("SetCookie"));
        }
    }
}

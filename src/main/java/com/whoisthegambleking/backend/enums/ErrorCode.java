package com.whoisthegambleking.backend.enums;

import org.springframework.http.HttpStatus;

/** Stable API error codes. Names are serialized as JSON strings. */
public enum ErrorCode {
    VALIDATION_ERROR("Invalid request", HttpStatus.BAD_REQUEST),
    INVALID_REQUEST("Invalid request format or parameters", HttpStatus.BAD_REQUEST),
    UNSUPPORTED_MEDIA_TYPE("Unsupported media type", HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    METHOD_NOT_ALLOWED("HTTP method is not supported for this endpoint", HttpStatus.METHOD_NOT_ALLOWED),
    FILE_TOO_LARGE("Maximum upload size is 10 MB", HttpStatus.PAYLOAD_TOO_LARGE),
    INVALID_AUDIO("File must contain valid MP3 audio", HttpStatus.BAD_REQUEST),
    AUDIO_FILE_TOO_LARGE("Audio exceeds the accepted upload limit", HttpStatus.PAYLOAD_TOO_LARGE),
    AUDIO_VALIDATION_TIMEOUT("Audio validation exceeded its processing budget", HttpStatus.SERVICE_UNAVAILABLE),
    AUDIO_STORAGE_UNAVAILABLE("Audio storage is temporarily unavailable", HttpStatus.SERVICE_UNAVAILABLE),
    AUDIO_OBJECT_NOT_FOUND("Uploaded audio object not found", HttpStatus.NOT_FOUND),
    AUDIO_ASSET_NOT_FOUND("Audio asset not found", HttpStatus.NOT_FOUND),
    AUDIO_REVIEW_STATE_CONFLICT("Audio cannot be approved in its current state", HttpStatus.CONFLICT),
    AUDIO_APPROVAL_REQUIRES_CONTENT("Approve advisor content before approving its audio", HttpStatus.CONFLICT),
    AUDIO_ASSET_STATE_CONFLICT("Audio asset cannot be previewed in its current state", HttpStatus.CONFLICT),
    AUDIO_PLAYBACK_EXPIRED("The audio playback window has expired", HttpStatus.CONFLICT),
    AUDIO_LOCATION_UNAVAILABLE("Audio storage location is unavailable", HttpStatus.CONFLICT),
    AUDIO_UPLOAD_TICKET_NOT_FOUND("Audio upload ticket not found", HttpStatus.NOT_FOUND),
    AUDIO_UPLOAD_NOT_EXPIRED("Audio upload ticket has not expired", HttpStatus.CONFLICT),
    AUDIO_UPLOAD_EXPIRED("Audio upload ticket expired or has no signing time remaining", HttpStatus.CONFLICT),
    AUDIO_UPLOAD_CONFLICT("Audio upload object changed or already exists", HttpStatus.CONFLICT),
    INVALID_JSON("Expected an array matching the question-bank format; duplicate keys are forbidden", HttpStatus.BAD_REQUEST),
    QUESTION_ID_MISMATCH("Body ID must match the source ID in the URL", HttpStatus.BAD_REQUEST),
    QUESTION_NOT_FOUND("Question not found", HttpStatus.NOT_FOUND),
    QUESTION_REPORT_NOT_FOUND("Question report not found", HttpStatus.NOT_FOUND),
    QUESTION_REPORT_STATE_CONFLICT("Question report cannot be reviewed in its current state", HttpStatus.CONFLICT),
    QUESTION_NOT_ENCOUNTERED("Question has not been opened in this session", HttpStatus.NOT_FOUND),
    QUESTION_ALREADY_REPORTED("Question version already reported", HttpStatus.CONFLICT),
    QUESTION_VERSION_NOT_FOUND("Question version not found", HttpStatus.NOT_FOUND),
    ADVISOR_CONTENT_NOT_FOUND("Advisor response not found", HttpStatus.NOT_FOUND),
    ADVISOR_CONTENT_STATE_CONFLICT("Disabled content requires a new draft", HttpStatus.CONFLICT),
    ADVISOR_NOT_FOUND("Advisor not found", HttpStatus.NOT_FOUND),
    GAME_RULE_NOT_FOUND("Game rule version not found", HttpStatus.NOT_FOUND),
    GAME_RULE_UNAVAILABLE("No game rule is active", HttpStatus.SERVICE_UNAVAILABLE),
    GAME_RULE_MUTATION_DISABLED("Game rules are fixed and managed by the application", HttpStatus.CONFLICT),
    GAME_TIMER_NOT_SUPPORTED("This rule set does not support the selected timing option", HttpStatus.BAD_REQUEST),
    ACTIVE_GAME_SESSION_EXISTS("Player already has an active game session", HttpStatus.CONFLICT),
    GAME_SESSION_NOT_FOUND("Game session not found", HttpStatus.NOT_FOUND),
    GAME_SESSION_STATE_CONFLICT("Game phase or current question does not match this command", HttpStatus.CONFLICT),
    GAME_ANSWER_EXPIRED("The answer deadline has passed", HttpStatus.CONFLICT),
    GAME_ANSWER_NOT_FOUND("Answer result not found", HttpStatus.NOT_FOUND),
    GAME_LIFELINE_ALREADY_USED("This lifeline was already used in this game", HttpStatus.CONFLICT),
    GAME_LIFELINE_LOCKED("This lifeline is not unlocked yet", HttpStatus.CONFLICT),
    GAME_LIFELINE_CONTENT_UNAVAILABLE("No suitable approved content is available for this lifeline", HttpStatus.CONFLICT),
    GAME_OPTION_ELIMINATED("This option was eliminated by a lifeline", HttpStatus.CONFLICT),
    REQUEST_ID_CONFLICT("Request ID was already used with a different payload", HttpStatus.CONFLICT),
    INSUFFICIENT_QUESTIONS("Not enough eligible questions satisfy this rule set", HttpStatus.CONFLICT),
    QUESTION_SELECTION_UNAVAILABLE("Question selection limit reached; retry later", HttpStatus.SERVICE_UNAVAILABLE),
    SESSION_NOT_FOUND("Session not found", HttpStatus.NOT_FOUND),
    ACCOUNT_NOT_FOUND("Account not found", HttpStatus.NOT_FOUND),
    PLAYER_NOT_FOUND("Player not found", HttpStatus.NOT_FOUND),
    PLAYER_ALREADY_REGISTERED("Player already has an account", HttpStatus.CONFLICT),
    REGISTRATION_CONFLICT("Registration could not be completed with these details", HttpStatus.CONFLICT),
    INVALID_FILTER("Invalid filter parameters", HttpStatus.BAD_REQUEST),
    IMPORT_VALIDATION_FAILED("No data was written", HttpStatus.UNPROCESSABLE_CONTENT),
    CONCURRENT_MODIFICATION("Data changed concurrently; retry the operation", HttpStatus.CONFLICT),
    UNAUTHENTICATED("Authentication required", HttpStatus.UNAUTHORIZED),
    INVALID_SIGNUP_SESSION("Signup session is invalid or expired", HttpStatus.UNAUTHORIZED),
    INVALID_SIGNUP_OTP("Signup code is invalid or unavailable", HttpStatus.BAD_REQUEST),
    SIGNUP_PENDING("Signup is already pending", HttpStatus.CONFLICT),
    SIGNUP_ALREADY_COMPLETED("Signup already completed; sign in to continue", HttpStatus.CONFLICT),
    SIGNUP_IN_PROGRESS("Signup verification is in progress", HttpStatus.CONFLICT),
    SIGNUP_UNAVAILABLE("Signup verification is temporarily unavailable", HttpStatus.SERVICE_UNAVAILABLE),
    INVALID_RESET_TOKEN("Password reset link is invalid or expired", HttpStatus.BAD_REQUEST),
    INVALID_CURRENT_PASSWORD("Current password is incorrect", HttpStatus.UNAUTHORIZED),
    INVALID_CREDENTIALS("Invalid email or password", HttpStatus.UNAUTHORIZED),
    FORBIDDEN("Access denied", HttpStatus.FORBIDDEN),
    INVALID_CSRF_TOKEN("CSRF token is missing or invalid", HttpStatus.FORBIDDEN),
    INVALID_TOKEN("Access token is invalid or expired", HttpStatus.UNAUTHORIZED),
    INVALID_REFRESH_TOKEN("Refresh token is invalid or expired", HttpStatus.UNAUTHORIZED),
    REFRESH_ALREADY_ISSUED("Refresh credential already issued for this session", HttpStatus.CONFLICT),
    RATE_LIMITED("Too many requests; try again later", HttpStatus.TOO_MANY_REQUESTS),
    RATE_LIMIT_UNAVAILABLE("Request rate protection is temporarily unavailable", HttpStatus.SERVICE_UNAVAILABLE),
    INTERNAL_ERROR("Request could not be completed", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String message;
    private final HttpStatus status;

    ErrorCode(String message, HttpStatus status) {
        this.message = message;
        this.status = status;
    }

    public String getMessage() { return message; }
    public HttpStatus getStatus() { return status; }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.QuestionReportCreateRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.dto.response.QuestionReportResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.QuestionReportQueryService;
import com.whoisthegambleking.backend.service.QuestionReportSubmissionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
public class QuestionReportController {
    private static final Set<String> LIST_PARAMETERS = Set.of("status", "page", "size");
    private static final Pattern UUID_SHAPE = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final QuestionReportSubmissionService submissions;
    private final QuestionReportQueryService queries;

    public QuestionReportController(QuestionReportSubmissionService submissions, QuestionReportQueryService queries) {
        this.submissions = submissions;
        this.queries = queries;
    }

    @PostMapping(path = "/api/game-sessions/{sessionId}/question-reports", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<QuestionReportResponse>> submit(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable String sessionId, @Valid @RequestBody QuestionReportCreateRequest body, HttpServletRequest request) {
        validateQuery(request, Set.of());
        var result = submissions.submit(principal, uuid(sessionId), body.requestId(), body.questionNumber(), body.description());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(ApiResponse.success(result.report()));
    }

    @GetMapping("/api/players/me/question-reports/{reportId}")
    public ResponseEntity<ApiResponse<QuestionReportResponse>> get(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable String reportId, HttpServletRequest request) {
        validateQuery(request, Set.of());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(queries.getOwned(principal, uuid(reportId))));
    }

    @GetMapping("/api/players/me/question-reports")
    public ResponseEntity<ApiResponse<PageResponse<QuestionReportResponse>>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(required = false) QuestionReportStatus status,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, HttpServletRequest request) {
        validateQuery(request, LIST_PARAMETERS);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(queries.listOwned(principal, status, page, size)));
    }

    private UUID uuid(String value) {
        if (value.length() != 36 || !UUID_SHAPE.matcher(value).matches()) throw new AppException(ErrorCode.INVALID_REQUEST);
        return UUID.fromString(value);
    }

    private void validateQuery(HttpServletRequest request, Set<String> allowed) {
        for (var entry : request.getParameterMap().entrySet()) {
            String key = entry.getKey();
            if (!allowed.contains(key) || entry.getValue().length != 1) throw new AppException(ErrorCode.INVALID_FILTER);
            String value = entry.getValue()[0];
            int maxLength = key.equals("status") ? 9 : 11;
            if (value.isBlank() || !value.equals(value.strip()) || value.length() > maxLength) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
        }
    }
}

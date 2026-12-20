package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.QuestionReportReviewRequest;
import com.whoisthegambleking.backend.dto.response.AdminQuestionReportDetailResponse;
import com.whoisthegambleking.backend.dto.response.AdminQuestionReportResponse;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.QuestionReportModerationService;
import com.whoisthegambleking.backend.service.QuestionReportQueryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/admin/question-reports")
@PreAuthorize("hasRole('ADMIN')")
public class AdminQuestionReportController {
    private static final Set<String> LIST_PARAMETERS = Set.of("status", "playerId", "questionVersionId", "page", "size");
    private static final Pattern UUID_SHAPE = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final QuestionReportQueryService queries;
    private final QuestionReportModerationService moderation;

    public AdminQuestionReportController(QuestionReportQueryService queries, QuestionReportModerationService moderation) {
        this.queries = queries;
        this.moderation = moderation;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<AdminQuestionReportResponse>>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(required = false) QuestionReportStatus status,
            @RequestParam(required = false) UUID playerId, @RequestParam(required = false) UUID questionVersionId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size, HttpServletRequest request) {
        validateQuery(request, LIST_PARAMETERS);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                queries.listAdmin(principal, status, playerId, questionVersionId, page, size)));
    }

    @GetMapping("/{reportId}")
    public ResponseEntity<ApiResponse<AdminQuestionReportDetailResponse>> get(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable String reportId, HttpServletRequest request) {
        validateQuery(request, Set.of());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(queries.getAdmin(principal, uuid(reportId))));
    }

    @PatchMapping(path = "/{reportId}/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AdminQuestionReportDetailResponse>> review(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable String reportId, @Valid @RequestBody QuestionReportReviewRequest body, HttpServletRequest request) {
        validateQuery(request, Set.of());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                moderation.review(principal, uuid(reportId), body.status(), body.expectedRevision(), body.reviewNote())));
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
            boolean uuid = key.equals("playerId") || key.equals("questionVersionId");
            int maxLength = uuid ? 36 : key.equals("status") ? 9 : 11;
            if (value.isBlank() || !value.equals(value.strip()) || value.length() > maxLength
                    || (uuid && !UUID_SHAPE.matcher(value).matches())) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
        }
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.dto.request.*;
import com.whoisthegambleking.backend.dto.response.*;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.service.*;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/admin/questions")
@PreAuthorize("hasRole('ADMIN')")
public class AdminQuestionController {
    private final QuestionImportService importer;
    private final QuestionService questions;

    public AdminQuestionController(QuestionImportService importer, QuestionService questions) {
        this.importer = importer;
        this.questions = questions;
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ImportReport>> importQuestions(@RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "false") boolean preview, Authentication actor) throws IOException {
        return importResponse(importer.importJson(file.getBytes(), preview, actor.getName()));
    }

    @GetMapping
    public ApiResponse<PageResponse<QuestionResponse>> search(
            @RequestParam(required = false) String text, @RequestParam(required = false) String category,
            @RequestParam(required = false) String subcategory, @RequestParam(required = false) String conceptKey,
            @RequestParam(required = false) Integer tier, @RequestParam(required = false) Integer difficulty,
            @RequestParam(required = false) QuestionStatus status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "sourceId") String sort, @RequestParam(defaultValue = "asc") String direction) {
        return ApiResponse.success(questions.search(text, category, subcategory, conceptKey,
                tier, difficulty, status, page, size, sort, direction));
    }

    @GetMapping("/{sourceId}")
    public ApiResponse<QuestionResponse> get(@PathVariable String sourceId,
            @RequestParam(required = false) Integer version) {
        return ApiResponse.success(questions.get(sourceId, version));
    }

    @GetMapping("/{sourceId}/versions")
    public ApiResponse<PageResponse<QuestionResponse>> versions(@PathVariable String sourceId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(questions.versions(sourceId, page, size));
    }

    @PutMapping("/{sourceId}")
    public ResponseEntity<ApiResponse<ImportReport>> update(@PathVariable String sourceId,
            @RequestBody QuestionImportRequest request, Authentication actor) {
        return importResponse(importer.update(sourceId, request, actor.getName()));
    }

    @PatchMapping("/{sourceId}/status")
    public ApiResponse<QuestionResponse> status(@PathVariable String sourceId,
            @RequestBody @Valid QuestionStatusRequest request, Authentication actor) {
        return ApiResponse.success(questions.changeStatus(sourceId, request.status(), actor.getName()));
    }

    private ResponseEntity<ApiResponse<ImportReport>> importResponse(ImportReport report) {
        if (!report.preview() && !report.errors().isEmpty()) {
            var code = ErrorCode.IMPORT_VALIDATION_FAILED;
            return ResponseEntity.status(code.getStatus()).body(new ApiResponse<>(report,
                    new ApiResponse.ApiError(code, code.getMessage(), List.of()),
                    org.slf4j.MDC.get("requestId")));
        }
        return ResponseEntity.ok(ApiResponse.success(report));
    }
}

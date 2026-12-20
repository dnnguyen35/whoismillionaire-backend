package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.AdvisorContentRequest;
import com.whoisthegambleking.backend.dto.request.AdvisorContentReviewRequest;
import com.whoisthegambleking.backend.dto.response.AdvisorContentResponse;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.service.AdvisorContentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/advisor-responses")
@PreAuthorize("hasRole('ADMIN')")
public class AdminAdvisorContentController {
    private final AdvisorContentService content;

    public AdminAdvisorContentController(AdvisorContentService content) { this.content = content; }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AdvisorContentResponse>> create(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestBody @Valid AdvisorContentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(content.createDraft(principal, request)));
    }

    @GetMapping("/{responseId}")
    public ApiResponse<AdvisorContentResponse> get(@AuthenticationPrincipal PlayerPrincipal principal, @PathVariable UUID responseId) {
        return ApiResponse.success(content.get(principal, responseId));
    }

    @PostMapping(value = "/{responseId}/approve", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AdvisorContentResponse> approve(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID responseId, @RequestBody @Valid AdvisorContentReviewRequest request) {
        return ApiResponse.success(content.approve(principal, responseId, request.expectedRevision()));
    }

    @PostMapping(value = "/{responseId}/disable", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AdvisorContentResponse> disable(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID responseId, @RequestBody @Valid AdvisorContentReviewRequest request) {
        return ApiResponse.success(content.disable(principal, responseId, request.expectedRevision()));
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.AdvisorCreateRequest;
import com.whoisthegambleking.backend.dto.request.AdvisorEnabledRequest;
import com.whoisthegambleking.backend.dto.response.AdvisorContentResponse;
import com.whoisthegambleking.backend.dto.response.AdvisorResponse;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.service.AdvisorAdministrationService;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/advisors")
@PreAuthorize("hasRole('ADMIN')")
public class AdminAdvisorController {
    private final AdvisorAdministrationService advisors;
    private final AdvisorContentService content;

    public AdminAdvisorController(AdvisorAdministrationService advisors, AdvisorContentService content) {
        this.advisors = advisors;
        this.content = content;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AdvisorResponse>> create(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestBody @Valid AdvisorCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(advisors.create(principal, request.displayName())));
    }

    @GetMapping
    public ApiResponse<PageResponse<AdvisorResponse>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(advisors.list(principal, page, size));
    }

    @GetMapping("/{advisorId}")
    public ApiResponse<AdvisorResponse> get(@AuthenticationPrincipal PlayerPrincipal principal, @PathVariable UUID advisorId) {
        return ApiResponse.success(advisors.get(principal, advisorId));
    }

    @PutMapping(value = "/{advisorId}/enabled", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AdvisorResponse> changeEnabled(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID advisorId, @RequestBody @Valid AdvisorEnabledRequest request) {
        return ApiResponse.success(advisors.changeEnabled(principal, advisorId, request.enabled(), request.expectedRevision()));
    }

    @GetMapping("/{advisorId}/responses")
    public ApiResponse<PageResponse<AdvisorContentResponse>> responses(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID advisorId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(content.list(principal, advisorId, page, size));
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.AudioCommandRequest;
import com.whoisthegambleking.backend.dto.request.AudioUploadInitiationRequest;
import com.whoisthegambleking.backend.dto.request.AudioUploadPolicyRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AudioAssetResponse;
import com.whoisthegambleking.backend.dto.response.AudioPresignedRequestResponse;
import com.whoisthegambleking.backend.dto.response.AudioUploadAcceptanceResponse;
import com.whoisthegambleking.backend.dto.response.AudioUploadPolicyResponse;
import com.whoisthegambleking.backend.dto.response.AudioUploadTicketResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.AudioAdministrationService;
import com.whoisthegambleking.backend.service.AudioStagingCleanupService;
import com.whoisthegambleking.backend.service.AudioUploadFinalizationService;
import com.whoisthegambleking.backend.service.AudioUploadInitiationService;
import com.whoisthegambleking.backend.service.AudioUploadPolicyService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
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

import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/audio")
@PreAuthorize("hasRole('ADMIN')")
public class AdminAudioController {
    private final AudioUploadInitiationService initiation;
    private final AudioUploadFinalizationService finalization;
    private final AudioAdministrationService administration;
    private final AudioUploadPolicyService policy;
    private final AudioStagingCleanupService cleanup;

    public AdminAudioController(AudioUploadInitiationService initiation, AudioUploadFinalizationService finalization,
                                AudioAdministrationService administration, AudioUploadPolicyService policy, AudioStagingCleanupService cleanup) {
        this.initiation = initiation; this.finalization = finalization;
        this.administration = administration; this.policy = policy; this.cleanup = cleanup;
    }

    @PostMapping(value = "/upload-tickets", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudioUploadTicketResponse>> initiate(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestBody @Valid AudioUploadInitiationRequest body, HttpServletRequest request) {
        requireQuery(request, Set.of());
        var result = initiation.initiate(principal, body.advisorResponseId(), body.requestId());
        return respond(result, result.replayed() ? HttpStatus.OK : HttpStatus.CREATED);
    }

    @PostMapping(value = "/upload-tickets/{ticketId}/finalize", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudioUploadAcceptanceResponse>> finalizeUpload(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID ticketId, @RequestBody @Valid AudioCommandRequest body, HttpServletRequest request) {
        requireQuery(request, Set.of());
        var result = finalization.finalizeUpload(principal, ticketId);
        return respond(result, result.replayed() ? HttpStatus.OK : HttpStatus.CREATED);
    }

    @GetMapping("/assets/{assetId}")
    public ResponseEntity<ApiResponse<AudioAssetResponse>> get(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID assetId, HttpServletRequest request) {
        requireQuery(request, Set.of());
        return respond(administration.get(principal, assetId), HttpStatus.OK);
    }

    @GetMapping("/assets")
    public ResponseEntity<ApiResponse<PageResponse<AudioAssetResponse>>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam UUID advisorResponseId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, HttpServletRequest request) {
        requireQuery(request, Set.of("advisorResponseId", "page", "size"));
        return respond(administration.list(principal, advisorResponseId, page, size), HttpStatus.OK);
    }

    @PostMapping(value = "/assets/{assetId}/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudioPresignedRequestResponse>> preview(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID assetId, @RequestBody @Valid AudioCommandRequest body, HttpServletRequest request) {
        requireQuery(request, Set.of());
        return respond(administration.preview(principal, assetId), HttpStatus.OK);
    }

    @GetMapping("/upload-policy")
    public ResponseEntity<ApiResponse<AudioUploadPolicyResponse>> policy(@AuthenticationPrincipal PlayerPrincipal principal,
            HttpServletRequest request) {
        requireQuery(request, Set.of());
        return respond(policy.get(principal), HttpStatus.OK);
    }

    @PutMapping(value = "/upload-policy", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudioUploadPolicyResponse>> changePolicy(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestBody @Valid AudioUploadPolicyRequest body, HttpServletRequest request) {
        requireQuery(request, Set.of());
        return respond(policy.change(principal, body.maxUploadBytes(), body.expectedRevision()), HttpStatus.OK);
    }

    @PostMapping(value = "/upload-tickets/{ticketId}/cleanup", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> cleanup(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID ticketId, @RequestBody @Valid AudioCommandRequest body, HttpServletRequest request) {
        requireQuery(request, Set.of());
        cleanup.cleanup(principal, ticketId);
        return respond(null, HttpStatus.OK);
    }

    private void requireQuery(HttpServletRequest request, Set<String> allowed) {
        if (request.getParameterMap().entrySet().stream().anyMatch(entry ->
                !allowed.contains(entry.getKey()) || entry.getValue().length != 1)) throw new AppException(ErrorCode.INVALID_FILTER);
    }

    private <T> ResponseEntity<ApiResponse<T>> respond(T value, HttpStatus status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ApiResponse.success(value));
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.AudioReviewRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AudioAssetResponse;
import com.whoisthegambleking.backend.dto.response.AudioPublicationResponse;
import com.whoisthegambleking.backend.dto.response.AudioReviewResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.AudioReviewService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/audio")
@PreAuthorize("hasRole('ADMIN')")
public class AdminAudioReviewController {
    private final AudioReviewService review;

    public AdminAudioReviewController(AudioReviewService review) { this.review=review; }

    @PostMapping(value="/assets/{assetId}/approve",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudioReviewResponse>> approve(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID assetId,@RequestBody @Valid AudioReviewRequest body,HttpServletRequest request) {
        requireQuery(request,Set.of());
        return respond(review.approve(principal,assetId,body.expectedRevision(),body.expectedPublicationRevision()));
    }

    @PostMapping(value="/assets/{assetId}/disable",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudioReviewResponse>> disable(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID assetId,@RequestBody @Valid AudioReviewRequest body,HttpServletRequest request) {
        requireQuery(request,Set.of());
        return respond(review.disable(principal,assetId,body.expectedRevision(),body.expectedPublicationRevision()));
    }

    @GetMapping("/publications/{responseId}")
    public ResponseEntity<ApiResponse<AudioPublicationResponse>> current(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID responseId,HttpServletRequest request) {
        requireQuery(request,Set.of());
        return respond(review.current(principal,responseId));
    }

    @GetMapping("/review-queue")
    public ResponseEntity<ApiResponse<PageResponse<AudioAssetResponse>>> queue(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(defaultValue="DRAFT") AudioAssetStatus status,@RequestParam(required=false) UUID advisorResponseId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,HttpServletRequest request) {
        requireQuery(request,Set.of("status","advisorResponseId","page","size"));
        return respond(review.queue(principal,status,advisorResponseId,page,size));
    }

    private void requireQuery(HttpServletRequest request,Set<String> allowed) {
        if (request.getParameterMap().entrySet().stream().anyMatch(entry -> !allowed.contains(entry.getKey())
                || entry.getValue().length!=1 || entry.getValue()[0].isBlank())) throw new AppException(ErrorCode.INVALID_FILTER);
    }

    private <T> ResponseEntity<ApiResponse<T>> respond(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(value));
    }
}

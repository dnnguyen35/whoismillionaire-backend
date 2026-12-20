package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameQuestionCommandRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AudioPresignedRequestResponse;
import com.whoisthegambleking.backend.dto.response.PhoneFriendResponse;
import com.whoisthegambleking.backend.service.PhoneFriendService;
import com.whoisthegambleking.backend.service.PhoneFriendAudioService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
@RequestMapping("/api/game-sessions/{sessionId}/lifelines/phone-a-friend")
public class PhoneFriendController {
    private final PhoneFriendService phone;
    private final PhoneFriendAudioService audio;

    public PhoneFriendController(PhoneFriendService phone, PhoneFriendAudioService audio) {
        this.phone = phone;
        this.audio = audio;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PhoneFriendResponse>> use(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameQuestionCommandRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                phone.use(principal, sessionId, request.requestId(), request.questionNumber())));
    }

    @GetMapping("/audio/{questionNumber}")
    public ResponseEntity<ApiResponse<AudioPresignedRequestResponse>> audio(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @PathVariable @Min(1) @Max(100) int questionNumber) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                audio.playback(principal, sessionId, questionNumber)));
    }
}

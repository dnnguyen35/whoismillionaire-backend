package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameAnswerRequest;
import com.whoisthegambleking.backend.dto.request.GameExitRequest;
import com.whoisthegambleking.backend.dto.request.GameSessionCreateRequest;
import com.whoisthegambleking.backend.dto.request.GameQuestionCommandRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.dto.response.GameSessionResultResponse;
import com.whoisthegambleking.backend.dto.response.GameSessionCreatedResponse;
import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.dto.response.FiftyFiftyResponse;
import com.whoisthegambleking.backend.service.GameSessionCreationService;
import com.whoisthegambleking.backend.service.GamePresentationService;
import com.whoisthegambleking.backend.service.GameAnswerService;
import com.whoisthegambleking.backend.service.GameExitService;
import com.whoisthegambleking.backend.service.FiftyFiftyService;
import com.whoisthegambleking.backend.service.AudienceService;
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import com.whoisthegambleking.backend.mapper.GameExitMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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
@RequestMapping("/api/game-sessions")
public class GameSessionController {
    private final GameSessionCreationService creation;

    private final GamePresentationService presentation;
    private final GameAnswerService answers;
    private final GameExitService exits;
    private final GameExitMapper exitMapper;
    private final FiftyFiftyService fiftyFifty;
    private final AudienceService audience;

    public GameSessionController(GameSessionCreationService creation, GamePresentationService presentation, GameAnswerService answers,
            GameExitService exits, GameExitMapper exitMapper, FiftyFiftyService fiftyFifty, AudienceService audience) {
        this.creation = creation;
        this.presentation = presentation;
        this.answers = answers;
        this.exits = exits;
        this.exitMapper = exitMapper;
        this.fiftyFifty = fiftyFifty;
        this.audience = audience;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GameSessionCreatedResponse>> create(@AuthenticationPrincipal PlayerPrincipal principal,
            @Valid @RequestBody GameSessionCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                creation.createResponse(principal, request.requestId(), request.timerEnabled())));
    }

    @PostMapping(path = "/{sessionId}/open-question", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GamePresentationResponse>> openQuestion(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameQuestionCommandRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                presentation.open(principal, sessionId, request.requestId(), request.questionNumber())));
    }

    @GetMapping("/{sessionId}/current-question")
    public ResponseEntity<ApiResponse<GamePresentationResponse>> currentQuestion(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                presentation.current(principal, sessionId)));
    }

    @PostMapping(path = "/{sessionId}/start-answering", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GamePresentationResponse>> startAnswering(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameQuestionCommandRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                presentation.startAnswering(principal, sessionId, request.requestId(), request.questionNumber())));
    }

    @PostMapping(path = "/{sessionId}/lifelines/fifty-fifty", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<FiftyFiftyResponse>> fiftyFifty(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameQuestionCommandRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                fiftyFifty.use(principal, sessionId, request.requestId(), request.questionNumber())));
    }

    @PostMapping(path = "/{sessionId}/lifelines/ask-audience", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AudienceResponse>> askAudience(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameQuestionCommandRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                audience.use(principal, sessionId, request.requestId(), request.questionNumber())));
    }

    @PostMapping(path = "/{sessionId}/answers", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GameAnswerResponse>> answer(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameAnswerRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                answers.submit(principal, sessionId, request.requestId(), request.questionNumber(), request.selectedOption())));
    }

    @GetMapping("/{sessionId}/answers/{questionNumber}")
    public ResponseEntity<ApiResponse<GameAnswerResponse>> answerResult(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @PathVariable @Min(1) @Max(100) int questionNumber) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                answers.result(principal, sessionId, questionNumber)));
    }

    @PostMapping(path = "/{sessionId}/stop", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GameSessionResultResponse>> stop(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameExitRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                exitMapper.toResponse(exits.stop(principal, sessionId, request.requestId()))));
    }

    @PostMapping(path = "/{sessionId}/abandon", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GameSessionResultResponse>> abandon(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId, @Valid @RequestBody GameExitRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                exitMapper.toResponse(exits.abandon(principal, sessionId, request.requestId()))));
    }

    @GetMapping("/{sessionId}/result")
    public ResponseEntity<ApiResponse<GameSessionResultResponse>> result(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                exitMapper.toResponse(exits.result(principal, sessionId))));
    }
}

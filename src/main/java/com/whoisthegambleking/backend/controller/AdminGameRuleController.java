package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleActivationRequest;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleActivationResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleCreatedResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleSummaryResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.mapper.GameRuleMapper;
import com.whoisthegambleking.backend.service.GameRuleAdministrationService;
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
@RequestMapping("/api/admin/game-rules")
@PreAuthorize("hasRole('ADMIN')")
public class AdminGameRuleController {
    private final GameRuleAdministrationService rules;
    private final GameRuleMapper mapper;

    public AdminGameRuleController(GameRuleAdministrationService rules, GameRuleMapper mapper) {
        this.rules = rules;
        this.mapper = mapper;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<GameRuleCreatedResponse>> create(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestBody @Valid GameRuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(mapper.toCreated(rules.create(principal, request))));
    }

    @GetMapping
    public ApiResponse<PageResponse<GameRuleSummaryResponse>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(rules.list(principal, page, size));
    }

    @GetMapping("/{ruleSetId}")
    public ApiResponse<GameRuleResponse> get(@AuthenticationPrincipal PlayerPrincipal principal, @PathVariable UUID ruleSetId) {
        return ApiResponse.success(rules.get(principal, ruleSetId));
    }

    @GetMapping("/activations/{mode}")
    public ApiResponse<GameRuleActivationResponse> activation(@AuthenticationPrincipal PlayerPrincipal principal, @PathVariable GameMode mode) {
        return ApiResponse.success(rules.getActivation(principal, mode));
    }

    @PutMapping(value = "/activations/{mode}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<GameRuleActivationResponse> activate(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable GameMode mode, @RequestBody @Valid GameRuleActivationRequest request) {
        return ApiResponse.success(rules.activate(principal, mode, request.ruleSetId(), request.expectedRevision()));
    }
}

package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.GameLifelineAvailabilityResponse;
import com.whoisthegambleking.backend.dto.response.PlayerGameRulesResponse;
import com.whoisthegambleking.backend.service.PlayerGameRuleService;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PlayerGameRuleController {
    private final PlayerGameRuleService rules;

    public PlayerGameRuleController(PlayerGameRuleService rules) { this.rules = rules; }

    @GetMapping("/api/game-rules/current")
    public ResponseEntity<ApiResponse<PlayerGameRulesResponse>> currentRules(@AuthenticationPrincipal PlayerPrincipal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(rules.current(principal)));
    }

    @GetMapping("/api/game-sessions/{sessionId}/rules")
    public ResponseEntity<ApiResponse<PlayerGameRulesResponse>> sessionRules(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(rules.saved(principal, sessionId)));
    }

    @GetMapping("/api/game-sessions/{sessionId}/lifelines")
    public ResponseEntity<ApiResponse<GameLifelineAvailabilityResponse>> lifelines(@AuthenticationPrincipal PlayerPrincipal principal,
            @PathVariable UUID sessionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(rules.lifelines(principal, sessionId)));
    }
}

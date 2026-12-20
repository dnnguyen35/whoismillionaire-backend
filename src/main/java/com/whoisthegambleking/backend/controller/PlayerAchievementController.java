package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.PlayerAchievementResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.PlayerAchievementService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/players/me/achievements")
public class PlayerAchievementController {
    private final PlayerAchievementService achievements;

    public PlayerAchievementController(PlayerAchievementService achievements) { this.achievements = achievements; }

    @GetMapping
    public ResponseEntity<ApiResponse<List<PlayerAchievementResponse>>> summary(
            @AuthenticationPrincipal PlayerPrincipal principal, HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new AppException(ErrorCode.INVALID_FILTER);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(achievements.summary(principal)));
    }
}

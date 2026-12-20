package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.LeaderboardResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.LeaderboardService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/leaderboard")
public class LeaderboardController {
    private static final Set<String> PARAMETERS = Set.of("ruleSetId", "timerEnabled", "period", "page", "size");
    private static final Pattern UUID_SHAPE = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private final LeaderboardService leaderboard;

    public LeaderboardController(LeaderboardService leaderboard) { this.leaderboard = leaderboard; }

    @GetMapping
    public ResponseEntity<ApiResponse<LeaderboardResponse>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(required = false) UUID ruleSetId, @RequestParam(required = false) Boolean timerEnabled,
            @RequestParam(required = false) LeaderboardPeriod period, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, HttpServletRequest request) {
        validateQuery(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                leaderboard.list(principal, ruleSetId, timerEnabled, period, page, size)));
    }

    private void validateQuery(HttpServletRequest request) {
        for (var entry : request.getParameterMap().entrySet()) {
            String name = entry.getKey();
            if (!PARAMETERS.contains(name) || entry.getValue().length != 1) throw new AppException(ErrorCode.INVALID_FILTER);
            String value = entry.getValue()[0];
            int maxLength = switch (name) {
                case "ruleSetId" -> 36;
                case "timerEnabled" -> 5;
                case "period" -> 8;
                default -> 11;
            };
            if (value.isBlank() || !value.equals(value.strip()) || value.length() > maxLength) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
            if (name.equals("ruleSetId") && !UUID_SHAPE.matcher(value).matches()) throw new AppException(ErrorCode.INVALID_FILTER);
            if (name.equals("timerEnabled") && !value.equals("true") && !value.equals("false")) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
        }
    }
}

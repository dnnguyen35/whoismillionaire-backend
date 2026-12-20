package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.GameSessionResultResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.service.GameHistoryService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/game-sessions/history")
public class GameHistoryController {
    private static final Set<String> PARAMETERS = Set.of("page", "size", "timerEnabled", "result");
    private final GameHistoryService history;

    public GameHistoryController(GameHistoryService history) { this.history = history; }

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<GameSessionResultResponse>>> list(
            @AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Boolean timerEnabled,
            @RequestParam(required = false) GameSessionResult result, HttpServletRequest request) {
        validateQuery(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                history.list(principal, timerEnabled, result, page, size)));
    }

    private void validateQuery(HttpServletRequest request) {
        for (var entry : request.getParameterMap().entrySet()) {
            String name = entry.getKey();
            if (!PARAMETERS.contains(name) || entry.getValue().length != 1) throw new AppException(ErrorCode.INVALID_FILTER);
            String value = entry.getValue()[0];
            int maxLength = name.equals("timerEnabled") ? 5 : name.equals("result") ? 16 : 11;
            if (value.isBlank() || !value.equals(value.strip()) || value.length() > maxLength) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
            if (name.equals("timerEnabled") && !value.equals("true") && !value.equals("false")) {
                throw new AppException(ErrorCode.INVALID_FILTER);
            }
        }
    }
}

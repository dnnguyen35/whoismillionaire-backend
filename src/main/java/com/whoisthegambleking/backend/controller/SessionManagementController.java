package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AuthSessionResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.service.SessionManagementService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class SessionManagementController {
    private final SessionManagementService sessions;
    private final AuthCookies cookies;
    private final CookieCsrfTokenRepository csrf;

    public SessionManagementController(SessionManagementService sessions, AuthCookies cookies, CookieCsrfTokenRepository csrf) {
        this.sessions = sessions;
        this.cookies = cookies;
        this.csrf = csrf;
    }

    @GetMapping("/sessions")
    public ApiResponse<PageResponse<AuthSessionResponse>> list(@AuthenticationPrincipal PlayerPrincipal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(sessions.list(principal, page, size));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@AuthenticationPrincipal PlayerPrincipal principal,
                                    HttpServletRequest request, HttpServletResponse response) {
        sessions.logout(principal);
        clear(request, response);
        return ApiResponse.success(null);
    }

    @PostMapping("/logout-all")
    public ApiResponse<Void> logoutAll(@AuthenticationPrincipal PlayerPrincipal principal,
                                      HttpServletRequest request, HttpServletResponse response) {
        sessions.logoutAll(principal);
        clear(request, response);
        return ApiResponse.success(null);
    }

    @PostMapping("/sessions/{sessionId}/revoke")
    public ApiResponse<Void> revoke(@AuthenticationPrincipal PlayerPrincipal principal, @PathVariable UUID sessionId,
                                   HttpServletRequest request, HttpServletResponse response) {
        if (sessions.revoke(principal, sessionId)) clear(request, response);
        return ApiResponse.success(null);
    }

    private void clear(HttpServletRequest request, HttpServletResponse response) {
        cookies.clearRefresh(response);
        csrf.saveToken(null, request, response);
    }
}

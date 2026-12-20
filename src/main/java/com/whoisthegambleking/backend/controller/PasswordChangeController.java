package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.PasswordChangeRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.service.PasswordChangeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PasswordChangeController {
    private final PasswordChangeService passwords;
    private final AuthCookies cookies;
    private final CookieCsrfTokenRepository csrf;

    public PasswordChangeController(PasswordChangeService passwords, AuthCookies cookies, CookieCsrfTokenRepository csrf) {
        this.passwords = passwords;
        this.cookies = cookies;
        this.csrf = csrf;
    }

    @PostMapping(value = "/api/auth/password/change", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Void> change(@AuthenticationPrincipal PlayerPrincipal principal,
            @Valid @RequestBody PasswordChangeRequest body, HttpServletRequest request, HttpServletResponse response) {
        passwords.change(principal, body.currentPassword(), body.newPassword());
        cookies.clearRefresh(response);
        csrf.saveToken(null, request, response);
        return ApiResponse.success(null);
    }
}

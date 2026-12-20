package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.dto.request.PasswordForgotRequest;
import com.whoisthegambleking.backend.dto.request.PasswordResetRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.service.PasswordRecoveryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PasswordRecoveryController {
    private final PasswordRecoveryService recovery;
    private final AuthCookies cookies;
    private final CookieCsrfTokenRepository csrf;

    public PasswordRecoveryController(PasswordRecoveryService recovery, AuthCookies cookies, CookieCsrfTokenRepository csrf) {
        this.recovery = recovery;
        this.cookies = cookies;
        this.csrf = csrf;
    }

    @PostMapping(value = "/api/auth/password/forgot", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> forgot(@Valid @RequestBody PasswordForgotRequest body) {
        recovery.request(body.email());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success(null));
    }

    @PostMapping(value = "/api/auth/password/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Void> reset(@Valid @RequestBody PasswordResetRequest body,
                                   HttpServletRequest request, HttpServletResponse response) {
        recovery.reset(body.token(), body.newPassword());
        cookies.clearRefresh(response);
        csrf.saveToken(null, request, response);
        return ApiResponse.success(null);
    }
}

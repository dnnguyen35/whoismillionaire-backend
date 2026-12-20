package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.dto.request.LoginRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AuthenticationResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AuthenticationMapper;
import com.whoisthegambleking.backend.service.LoginAuthenticationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/login")
public class LoginController {
    private final LoginAuthenticationService authentication;
    private final AuthenticationMapper mapper;
    private final AuthCookies cookies;
    private final CookieCsrfTokenRepository csrfTokens;

    public LoginController(LoginAuthenticationService authentication, AuthenticationMapper mapper, AuthCookies cookies,
                           CookieCsrfTokenRepository csrfTokens) {
        this.authentication = authentication;
        this.mapper = mapper;
        this.cookies = cookies;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AuthenticationResponse> login(@Valid @RequestBody LoginRequest body,
                                           HttpServletRequest request, HttpServletResponse response) {
        LoginAuthenticationService.AuthenticatedLogin result;
        try {
            result = authentication.authenticate(body.email(), body.password());
        } catch (DataAccessException error) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var data = mapper.toResponse(result.login());
        // The service proxy has committed both the family and initial hash.
        cookies.writeRefresh(response, result.refresh().credential(), result.refresh().expiresAt());
        csrfTokens.saveToken(null, request, response);
        return ApiResponse.success(data);
    }
}

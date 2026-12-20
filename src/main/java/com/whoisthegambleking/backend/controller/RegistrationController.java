package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.dto.request.RegistrationRequest;
import com.whoisthegambleking.backend.dto.request.SignupOtpVerifyRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AuthenticationResponse;
import com.whoisthegambleking.backend.dto.response.SignupPendingResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AuthenticationMapper;
import com.whoisthegambleking.backend.mapper.SignupMapper;
import com.whoisthegambleking.backend.service.SignupOtpService;
import com.whoisthegambleking.backend.service.SignupCompletionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/register")
public class RegistrationController {
    private final SignupOtpService signup;
    private final SignupMapper pendingMapper;
    private final AuthenticationMapper authenticationMapper;
    private final AuthCookies cookies;
    private final CookieCsrfTokenRepository csrf;

    public RegistrationController(SignupOtpService signup, SignupMapper pendingMapper, AuthenticationMapper authenticationMapper,
                                AuthCookies cookies, CookieCsrfTokenRepository csrf) {
        this.signup = signup;
        this.pendingMapper = pendingMapper;
        this.authenticationMapper = authenticationMapper;
        this.cookies = cookies;
        this.csrf = csrf;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<SignupPendingResponse>> register(@Valid @RequestBody RegistrationRequest body,
            HttpServletRequest request, HttpServletResponse response) {
        var start = signup.register(cookies.readSignup(request), body);
        cookies.writeSignup(response, start.session().cookie(), start.session().pending().expiresAt());
        signup.deliverInitial(start);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success(pendingMapper.toResponse(start.session().pending())));
    }

    @GetMapping
    public ApiResponse<SignupPendingResponse> resume(HttpServletRequest request) {
        return ApiResponse.success(pendingMapper.toResponse(signup.resume(cookies.readSignup(request), null)));
    }

    @PostMapping("/resend")
    public ApiResponse<SignupPendingResponse> resend(HttpServletRequest request) {
        return ApiResponse.success(pendingMapper.toResponse(signup.resend(cookies.readSignup(request), null)));
    }

    @PostMapping(value = "/verify", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AuthenticationResponse>> verify(@Valid @RequestBody SignupOtpVerifyRequest body,
            HttpServletRequest request, HttpServletResponse response) {
        SignupCompletionService.RegisteredAccount result;
        try { result = signup.verify(cookies.readSignup(request), body.otp(), null); }
        catch (AppException exception) {
            if (exception.getErrorCode() == ErrorCode.SIGNUP_ALREADY_COMPLETED
                    || exception.getErrorCode() == ErrorCode.INVALID_SIGNUP_SESSION) cookies.clearSignup(response);
            throw exception;
        }
        var data = authenticationMapper.toResponse(result);
        cookies.writeRefresh(response, result.refresh().credential(), result.refresh().expiresAt());
        cookies.clearSignup(response);
        csrf.saveToken(null, request, response);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(data));
    }
}

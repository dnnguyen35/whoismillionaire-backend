package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.dto.response.AccessTokenResponse;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AccessTokenMapper;
import com.whoisthegambleking.backend.service.RefreshTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
@RequestMapping("/api/auth/refresh")
public class RefreshController {
    private final RefreshTokenService refresh;
    private final AuthCookies cookies;
    private final AccessTokenMapper mapper;

    public RefreshController(RefreshTokenService refresh, AuthCookies cookies, AccessTokenMapper mapper) {
        this.refresh = refresh;
        this.cookies = cookies;
        this.mapper = mapper;
    }

    @PostMapping
    public ApiResponse<AccessTokenResponse> refresh(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (request.getQueryString() != null || request.getInputStream().read() != -1) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        String credential = null;
        if (request.getCookies() != null) {
            for (var cookie : request.getCookies()) {
                if (!cookie.getName().equals(cookies.refreshName())) continue;
                if (credential != null || cookie.getValue() == null || cookie.getValue().length() != 43) {
                    throw invalidCredential(response);
                }
                credential = cookie.getValue();
            }
        }
        if (credential == null) throw invalidCredential(response);
        RefreshTokenService.Rotation result;
        try {
            // No outer transaction: a denied outcome may have committed reuse revocation.
            result = refresh.rotate(credential).orElse(null);
        } catch (DataAccessException error) {
            // Database failures are server failures, not invalid credentials/client conflicts.
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (result == null) throw invalidCredential(response);
        var body = mapper.toResponse(result.accessToken());
        cookies.writeRefresh(response, result.refreshCredential(), result.refreshExpiresAt());
        return ApiResponse.success(body);
    }

    private AppException invalidCredential(HttpServletResponse response) {
        cookies.clearRefresh(response);
        return new AppException(ErrorCode.INVALID_REFRESH_TOKEN);
    }
}

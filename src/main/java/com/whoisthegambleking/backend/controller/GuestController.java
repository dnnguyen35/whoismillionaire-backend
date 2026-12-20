package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.dto.request.GuestRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.AuthenticationResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AuthenticationMapper;
import com.whoisthegambleking.backend.service.GuestAuthenticationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/guest")
public class GuestController {
    private final GuestAuthenticationService guests;
    private final AuthenticationMapper mapper;
    private final AuthCookies cookies;
    private final CookieCsrfTokenRepository csrfTokens;

    public GuestController(GuestAuthenticationService guests, AuthenticationMapper mapper,
                                  AuthCookies cookies, CookieCsrfTokenRepository csrfTokens) {
        this.guests = guests;
        this.mapper = mapper;
        this.cookies = cookies;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AuthenticationResponse>> create(@Valid @RequestBody GuestRequest body,
                                                                       HttpServletRequest request, HttpServletResponse response) {
        GuestAuthenticationService.AuthenticatedGuest result;
        try {
            result = guests.authenticate(body.nickname(), body.avatarCode());
        } catch (DataAccessException error) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var data = mapper.toResponse(result);
        cookies.writeRefresh(response, result.refresh().credential(), result.refresh().expiresAt());
        csrfTokens.saveToken(null, request, response);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(data));
    }
}

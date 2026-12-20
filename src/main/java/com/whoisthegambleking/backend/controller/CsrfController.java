package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.dto.response.CsrfResponse;
import com.whoisthegambleking.backend.mapper.CsrfMapper;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/csrf")
public class CsrfController {
    private final CsrfMapper mapper;

    public CsrfController(CsrfMapper mapper) { this.mapper = mapper; }

    @GetMapping
    public ResponseEntity<ApiResponse<CsrfResponse>> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(mapper.toResponse(token)));
    }
}

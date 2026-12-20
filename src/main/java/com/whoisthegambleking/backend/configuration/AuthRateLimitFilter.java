package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.enums.RateLimitOperation;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.exception.RateLimitExceededException;
import com.whoisthegambleking.backend.service.RedisRateLimitService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;

// Constructed only inside the security chain, never registered as a servlet filter bean.
public class AuthRateLimitFilter extends OncePerRequestFilter {
    private static final RequestMatcher REFRESH = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/auth/refresh");
    private static final RequestMatcher LOGIN = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/auth/login");
    private static final RequestMatcher REGISTER = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/auth/register");
    private static final RequestMatcher UPGRADE = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/auth/upgrade");
    private static final RequestMatcher GUEST = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/auth/guest");
    private static final RequestMatcher PASSWORD_CHANGE = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/auth/password/change");
    private static final RequestMatcher PASSWORD_FORGOT = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/password/forgot");
    private static final RequestMatcher PASSWORD_RESET = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/password/reset");
    private static final RequestMatcher REGISTER_VERIFY = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/register/verify");
    private static final RequestMatcher REGISTER_RESEND = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/register/resend");
    private static final RequestMatcher UPGRADE_VERIFY = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/upgrade/verify");
    private static final RequestMatcher UPGRADE_RESEND = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/upgrade/resend");
    private static final RequestMatcher QUESTION_REPORT = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.POST, "/api/game-sessions/{sessionId}/question-reports");
    private final RedisRateLimitService limits;
    private final ObjectMapper mapper;

    public AuthRateLimitFilter(RedisRateLimitService limits, ObjectMapper mapper) {
        this.limits = limits;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !REFRESH.matches(request) && !LOGIN.matches(request) && !REGISTER.matches(request)
                && !UPGRADE.matches(request) && !GUEST.matches(request) && !PASSWORD_CHANGE.matches(request)
                && !PASSWORD_FORGOT.matches(request) && !PASSWORD_RESET.matches(request)
                && !REGISTER_VERIFY.matches(request) && !REGISTER_RESEND.matches(request)
                && !UPGRADE_VERIFY.matches(request) && !UPGRADE_RESEND.matches(request) && !QUESTION_REPORT.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        try {
            RateLimitOperation operation;
            if (QUESTION_REPORT.matches(request)) operation = RateLimitOperation.QUESTION_REPORT;
            else if (PASSWORD_CHANGE.matches(request) || PASSWORD_FORGOT.matches(request) || PASSWORD_RESET.matches(request)) operation = RateLimitOperation.PASSWORD_RESET;
            else if (GUEST.matches(request)) operation = RateLimitOperation.GUEST;
            else if (REGISTER.matches(request) || UPGRADE.matches(request)
                    || REGISTER_VERIFY.matches(request) || REGISTER_RESEND.matches(request)
                    || UPGRADE_VERIFY.matches(request) || UPGRADE_RESEND.matches(request)) operation = RateLimitOperation.REGISTER;
            else if (LOGIN.matches(request)) operation = RateLimitOperation.LOGIN;
            else operation = RateLimitOperation.REFRESH;
            limits.requireAllowance(operation, request.getRemoteAddr());
        } catch (AppException error) {
            response.setStatus(error.getStatus().value());
            response.setContentType("application/json");
            if (error instanceof RateLimitExceededException exceeded) {
                response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(exceeded.getRetryAfterSeconds()));
            }
            mapper.writeValue(response.getOutputStream(), ApiResponse.failure(error.getErrorCode(), List.of()));
            return;
        }
        chain.doFilter(request, response);
    }
}

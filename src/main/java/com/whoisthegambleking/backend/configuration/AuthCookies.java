package com.whoisthegambleking.backend.configuration;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Component
public class AuthCookies {
    private final boolean secure;
    private final Clock clock;

    public AuthCookies(AuthCookieProperties properties, Environment environment, Clock clock) {
        this.secure = properties.secure();
        this.clock = clock;
        if (!secure && (environment.acceptsProfiles(Profiles.of("prod"))
                || !environment.acceptsProfiles(Profiles.of("dev", "test")))) {
            throw new IllegalStateException("Insecure auth cookies are allowed only in dev/test");
        }
    }

    public String refreshName() { return secure ? "__Host-gk-refresh" : "gk-refresh"; }

    public String csrfName() { return secure ? "__Host-gk-csrf" : "gk-csrf"; }

    public String signupName() { return secure ? "__Host-gk-signup" : "gk-signup"; }

    public String readSignup(HttpServletRequest request) {
        String value = null;
        if (request.getCookies() == null) return null;
        for (var cookie : request.getCookies()) {
            if (!cookie.getName().equals(signupName())) continue;
            if (value != null || cookie.getValue() == null || !cookie.getValue().matches("[A-Za-z0-9_-]{43}")) {
                throw new AppException(ErrorCode.INVALID_SIGNUP_SESSION);
            }
            value = cookie.getValue();
        }
        return value;
    }

    public void writeSignup(HttpServletResponse response, String credential, Instant expiresAt) {
        long remaining = Duration.between(clock.instant(), expiresAt).getSeconds();
        if (remaining <= 0) { clearSignup(response); return; }
        var builder = ResponseCookie.from(signupName(), credential).maxAge(remaining);
        customize(builder);
        response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
    }

    public void clearSignup(HttpServletResponse response) {
        var builder = ResponseCookie.from(signupName(), "").maxAge(0);
        customize(builder);
        response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
    }

    public void customize(ResponseCookie.ResponseCookieBuilder builder) {
        builder.httpOnly(true).secure(secure).path("/").sameSite("Lax");
    }

    // Call only after the issuing/rotating transaction has committed.
    public void writeRefresh(HttpServletResponse response, String credential, Instant expiresAt) {
        long remainingSeconds = Duration.between(clock.instant(), expiresAt).getSeconds();
        if (remainingSeconds <= 0) {
            clearRefresh(response);
            return;
        }
        var builder = ResponseCookie.from(refreshName(), credential).maxAge(remainingSeconds);
        customize(builder);
        response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
    }

    public void clearRefresh(HttpServletResponse response) {
        var builder = ResponseCookie.from(refreshName(), "").maxAge(0);
        customize(builder);
        response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
    }
}

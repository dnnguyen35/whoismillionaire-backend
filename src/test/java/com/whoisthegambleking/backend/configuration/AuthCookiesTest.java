package com.whoisthegambleking.backend.configuration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthCookiesTest {
    private static final Instant NOW = Instant.parse("2026-12-06T15:00:00.100Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void productionCookiesShareHostOnlySecurePolicyAndClearingAttributesWithBoundedLifetime() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        var cookies = new AuthCookies(new AuthCookieProperties(true), environment, CLOCK);
        var response = new MockHttpServletResponse();
        cookies.writeRefresh(response, "public-fixture", NOW.plusMillis(7900));
        cookies.clearRefresh(response);
        var headers = response.getHeaders(HttpHeaders.SET_COOKIE);
        assertThat(headers).hasSize(2);
        assertThat(headers.getFirst()).startsWith("__Host-gk-refresh=public-fixture;").contains("Max-Age=7");
        assertThat(headers.get(1)).startsWith("__Host-gk-refresh=;").contains("Max-Age=0");
        for (String header : headers) assertSecurePolicy(header);

        var signupResponse = new MockHttpServletResponse();
        String signupSecret = "A".repeat(43);
        cookies.writeSignup(signupResponse, signupSecret, NOW.plusSeconds(300));
        cookies.clearSignup(signupResponse);
        assertThat(signupResponse.getHeaders(HttpHeaders.SET_COOKIE)).hasSize(2).allSatisfy(this::assertSecurePolicy);
        assertThat(signupResponse.getHeaders(HttpHeaders.SET_COOKIE).getFirst()).startsWith("__Host-gk-signup=" + signupSecret).contains("Max-Age=300");
        assertThat(signupResponse.getHeaders(HttpHeaders.SET_COOKIE).get(1)).startsWith("__Host-gk-signup=;").contains("Max-Age=0");
        var signupRequest = new MockHttpServletRequest();
        signupRequest.setCookies(new jakarta.servlet.http.Cookie(cookies.signupName(), signupSecret));
        assertThat(cookies.readSignup(signupRequest)).isEqualTo(signupSecret);

        var repository = new SecurityConfiguration().csrfTokenRepository(cookies);
        var request = new MockHttpServletRequest(); // Never let an HTTP request downgrade production cookie flags.
        var csrfResponse = new MockHttpServletResponse();
        repository.saveToken(repository.generateToken(request), request, csrfResponse);
        assertThat(csrfResponse.getHeader(HttpHeaders.SET_COOKIE)).startsWith("__Host-gk-csrf=");
        assertThat(csrfResponse.getHeader(HttpHeaders.SET_COOKIE)).contains("Path=/", "Secure", "HttpOnly").doesNotContain("Domain=");
        // MockHttpServletResponse omits SameSite for plain Servlet cookies in its header rendering.
        assertThat(csrfResponse.getCookie(cookies.csrfName()).getAttribute("SameSite")).isEqualTo("Lax");
        var cleared = new MockHttpServletResponse();
        repository.saveToken(null, request, cleared);
        assertThat(cleared.getHeader(HttpHeaders.SET_COOKIE)).startsWith("__Host-gk-csrf=;").contains("Max-Age=0");
        assertThat(cleared.getHeader(HttpHeaders.SET_COOKIE)).contains("Path=/", "Secure", "HttpOnly").doesNotContain("Domain=");
        assertThat(cleared.getCookie(cookies.csrfName()).getAttribute("SameSite")).isEqualTo("Lax");
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,dev", "default"})
    void insecureCookiesCannotStartOutsideLocalProfilesOrWhenProdAlsoActive(String profiles) {
        var environment = new MockEnvironment();
        environment.setActiveProfiles(profiles.split(","));
        assertThatThrownBy(() -> new AuthCookies(new AuthCookieProperties(false), environment, CLOCK))
                .isInstanceOf(IllegalStateException.class).hasMessage("Insecure auth cookies are allowed only in dev/test");
    }

    @Test
    void lessThanOneRemainingSecondClearsInsteadOfSendingExpiringSecret() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        var cookies = new AuthCookies(new AuthCookieProperties(false), environment, CLOCK);
        var response = new MockHttpServletResponse();
        cookies.writeRefresh(response, "public-fixture", NOW.plusMillis(900));
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).startsWith("gk-refresh=;")
                .contains("Max-Age=0", "Path=/", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Secure", "Domain=", "public-fixture");
    }

    private void assertSecurePolicy(String header) {
        assertThat(header).contains("Path=/", "Secure", "HttpOnly", "SameSite=Lax").doesNotContain("Domain=");
    }
}

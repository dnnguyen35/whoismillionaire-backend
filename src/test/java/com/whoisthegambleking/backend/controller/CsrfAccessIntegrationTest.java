package com.whoisthegambleking.backend.controller;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
class CsrfAccessIntegrationTest {
    private static final String PATH = "/api/auth/csrf";
    private final MockMvc mvc;
    private final AuthCookies cookies;
    private final SecretKey key;
    private final SecurityProperties security;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    CsrfAccessIntegrationTest(MockMvc mvc, AuthCookies cookies, SecretKey key, SecurityProperties security,
                              Clock clock, JdbcTemplate jdbc) {
        this.mvc = mvc;
        this.cookies = cookies;
        this.key = key;
        this.security = security;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    @Test
    void anonymousBootstrapReturnsMaskedTokenWithHttpOnlyLocalCookieAndNoSessionOrDbWrites() throws Exception {
        var before = authRows();
        String origin = security.allowedOrigins().getFirst();
        var first = mvc.perform(get(PATH).header(HttpHeaders.ORIGIN, origin)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(jsonPath("$.error").doesNotExist()).andReturn();
        var body = body(first);
        assertThat(body.get("data").get("headerName").asString()).isEqualTo("X-CSRF-TOKEN");
        String masked = token(first);
        var cookie = csrfCookie(first);
        assertThat(masked).isNotBlank().isNotEqualTo(cookie.getValue());
        assertThat(first.getResponse().getContentAsString()).doesNotContain(cookie.getValue());
        assertThat(first.getResponse().getHeader(HttpHeaders.SET_COOKIE)).startsWith("gk-csrf=")
                .contains("HttpOnly", "Path=/").doesNotContain("Secure", "Domain=");
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(body.get("traceId").asString()).isEqualTo(first.getResponse().getHeader("X-Request-ID"));
        assertStatelessNoStore(first);
        var second = mvc.perform(get(PATH).cookie(cookie)).andExpect(status().isOk()).andReturn();
        assertThat(token(second)).isNotEqualTo(masked); // XOR mask changes; persisted cookie is reused.
        assertThat(second.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertStatelessNoStore(second);
        assertThat(authRows()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong"})
    void unsafeAuthRequestRejectsMissingOrWrongHeaderEvenWithValidBearer(String input) throws Exception {
        var bootstrap = mvc.perform(get(PATH)).andReturn();
        var before = authRows();
        var request = post(PATH).cookie(csrfCookie(bootstrap)).header(HttpHeaders.AUTHORIZATION, bearer());
        if (input.equals("wrong")) request.header("X-CSRF-TOKEN", "invalid-masked-fixture");
        var result = mvc.perform(request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN"))
                .andExpect(jsonPath("$.data").doesNotExist()).andReturn();
        assertStatelessNoStore(result);
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(authRows()).isEqualTo(before);
    }

    @Test
    void maskedHeaderPassesCsrfButDoesNotExposeAnUnimplementedAuthMethod() throws Exception {
        var bootstrap = mvc.perform(get(PATH)).andReturn();
        var result = mvc.perform(post(PATH).cookie(csrfCookie(bootstrap)).header("X-CSRF-TOKEN", token(bootstrap))
                        .header(HttpHeaders.AUTHORIZATION, bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("FORBIDDEN")).andReturn();
        assertStatelessNoStore(result);
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"raw-cookie-header", "query-parameter"})
    void rawCookieValueAndQueryParameterCannotReplaceMaskedHeader(String input) throws Exception {
        var bootstrap = mvc.perform(get(PATH)).andReturn();
        var request = post(PATH).cookie(csrfCookie(bootstrap)).header(HttpHeaders.AUTHORIZATION, bearer());
        if (input.equals("raw-cookie-header")) request.header("X-CSRF-TOKEN", csrfCookie(bootstrap).getValue());
        else request.param("_csrf", token(bootstrap));
        var result = mvc.perform(request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN")).andReturn();
        assertStatelessNoStore(result);
    }

    @Test
    void credentialedPreflightAcceptsExplicitOriginAndCrossOriginBootstrapIsRejected() throws Exception {
        String origin = security.allowedOrigins().getFirst();
        var preflight = mvc.perform(options(PATH).header(HttpHeaders.ORIGIN, origin)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "X-CSRF-TOKEN"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true")).andReturn();
        assertThat(preflight.getRequest().getSession(false)).isNull();
        assertThat(preflight.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        var denied = mvc.perform(get(PATH).header(HttpHeaders.ORIGIN, "https://untrusted.example"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).andReturn();
        assertThat(denied.getRequest().getSession(false)).isNull();
        assertThat(denied.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    private String bearer() throws Exception {
        Instant now = clock.instant();
        var claims = new JWTClaimsSet.Builder().issuer(security.issuer()).audience(security.audience())
                .subject("019b0000-0000-7000-8000-000000000001").issueTime(Date.from(now.minusSeconds(1)))
                .expirationTime(Date.from(now.plusSeconds(600))).claim("principalType", "GUEST")
                .claim("authSessionId", "019b0000-0000-7000-8000-000000000002").claim("roles", List.of("PLAYER")).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(key));
        return "Bearer " + jwt.serialize();
    }

    private Cookie csrfCookie(MvcResult result) {
        var cookie = result.getResponse().getCookie(cookies.csrfName());
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private JsonNode body(MvcResult result) {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private String token(MvcResult result) { return body(result).get("data").get("token").asString(); }

    private void assertStatelessNoStore(MvcResult result) {
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).noneMatch(value -> value.contains("JSESSIONID"));
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    private Map<String, List<Map<String, Object>>> authRows() {
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("accounts", "players", "auth_sessions", "refresh_tokens")) {
            rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return rows;
    }
}

package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.service.RedisRateLimitService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.function.Supplier;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties({SecurityProperties.class, AuthProperties.class, AuthCookieProperties.class})
public class SecurityConfiguration {
    @Bean
    SecretKey jwtSecretKey(SecurityProperties properties, Environment environment) {
        byte[] keyBytes;
        if (properties.secretKey() != null && !properties.secretKey().isBlank()) {
            try {
                keyBytes = Base64.getDecoder().decode(properties.secretKey());
            } catch (IllegalArgumentException exception) {
                throw new IllegalStateException("JWT_SECRET_KEY must be valid Base64");
            }
            if (keyBytes.length < 32) {
                throw new IllegalStateException("JWT_SECRET_KEY must decode to at least 32 random bytes");
            }
        } else {
            if (environment.acceptsProfiles(Profiles.of("prod"))
                    || !environment.acceptsProfiles(Profiles.of("dev", "test"))) {
                throw new IllegalStateException("JWT_SECRET_KEY is required outside dev/test");
            }
            // Ephemeral dev/test key shared by issuance and verification.
            keyBytes = new byte[32];
            new SecureRandom().nextBytes(keyBytes);
        }
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSecretKey, SecurityProperties properties, Clock clock) {
        var decoder = NimbusJwtDecoder.withSecretKey(jwtSecretKey).macAlgorithm(MacAlgorithm.HS256).build();
        var timestamp = new JwtTimestampValidator(Duration.ZERO);
        timestamp.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamp,
                new JwtIssuerValidator(properties.issuer()),
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(properties.audience())),
                new JwtClaimValidator<Instant>("exp", expiry -> expiry != null && clock.instant().isBefore(expiry)),
                new PlayerPrincipalConverter(clock)::validate));
        return decoder;
    }

    @Bean
    CookieCsrfTokenRepository csrfTokenRepository(AuthCookies cookies) {
        var repository = new CookieCsrfTokenRepository();
        repository.setCookieName(cookies.csrfName());
        repository.setHeaderName("X-CSRF-TOKEN");
        repository.setCookieCustomizer(cookies::customize);
        return repository;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper, Clock clock,
                                            CookieCsrfTokenRepository csrfTokens, RedisRateLimitService limits, Environment environment) throws Exception {
        var converter = new PlayerPrincipalConverter(clock);
        var authPaths = PathPatternRequestMatcher.withDefaults().matcher("/api/auth/**");
        var maskedTokens = new XorCsrfTokenRequestAttributeHandler();
        var csrfHandler = new CsrfTokenRequestHandler() {
            @Override
            public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> token) {
                maskedTokens.handle(request, response, token);
            }

            @Override
            public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
                // Auth clients send the masked bootstrap token in the header only.
                return request.getHeader(token.getHeaderName()) == null ? null : maskedTokens.resolveCsrfTokenValue(request, token);
            }
        };
        // Install explicitly: Resource Server's CSRF configurer exempts Bearer
        // requests, but unsafe cookie-auth routes must remain protected with Bearer too.
        var csrfFilter = new CsrfFilter(csrfTokens);
        csrfFilter.setRequestHandler(csrfHandler);
        csrfFilter.setRequireCsrfProtectionMatcher(new AndRequestMatcher(CsrfFilter.DEFAULT_CSRF_MATCHER, authPaths));
        csrfFilter.setAccessDeniedHandler((request, response, error) -> {
            response.setStatus(ErrorCode.INVALID_CSRF_TOKEN.getStatus().value());
            response.setContentType("application/json");
            mapper.writeValue(response.getOutputStream(), ApiResponse.failure(ErrorCode.INVALID_CSRF_TOKEN, List.of()));
        });
        http.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(cors -> {})
                .csrf(csrf -> csrf.disable())
                .addFilterAt(csrfFilter, CsrfFilter.class)
                .addFilterBefore(new AuthRateLimitFilter(limits, mapper), CsrfFilter.class)
                .authorizeHttpRequests(auth -> {
                    boolean localDocumentation = environment.acceptsProfiles(Profiles.of("dev", "test"))
                            && !environment.acceptsProfiles(Profiles.of("prod"));
                    if (localDocumentation) {
                        if (environment.getProperty("springdoc.api-docs.enabled", Boolean.class, false)) {
                            auth.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml",
                                    "/v3/api-docs/swagger-config").permitAll();
                        }
                        if (environment.getProperty("springdoc.swagger-ui.enabled", Boolean.class, false)) {
                            auth.requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**").permitAll();
                        }
                    }
                    auth
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/refresh", "/api/auth/login", "/api/auth/register", "/api/auth/guest", "/api/auth/password/forgot", "/api/auth/password/reset").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/register").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/register/verify", "/api/auth/register/resend").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/upgrade").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/auth/upgrade", "/api/auth/upgrade/verify", "/api/auth/upgrade/resend").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/auth/sessions").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/auth/logout", "/api/auth/logout-all", "/api/auth/password/change", "/api/auth/sessions/*/revoke").authenticated()
                        .requestMatchers("/api/auth/**").denyAll()
                        .requestMatchers(HttpMethod.GET, "/api/question-categories").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll();
                })
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setStatus(ErrorCode.UNAUTHENTICATED.getStatus().value());
                            response.setContentType("application/json");
                            mapper.writeValue(response.getOutputStream(), ApiResponse.failure(ErrorCode.UNAUTHENTICATED, List.of()));
                        })
                        .accessDeniedHandler((request, response, error) -> {
                            response.setStatus(ErrorCode.FORBIDDEN.getStatus().value());
                            response.setContentType("application/json");
                            mapper.writeValue(response.getOutputStream(), ApiResponse.failure(ErrorCode.FORBIDDEN, List.of()));
                        }))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setStatus(ErrorCode.INVALID_TOKEN.getStatus().value());
                            response.setContentType("application/json");
                            mapper.writeValue(response.getOutputStream(), ApiResponse.failure(ErrorCode.INVALID_TOKEN, List.of()));
                        }));
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(SecurityProperties properties) {
        if (properties.allowedOrigins().stream().anyMatch(origin -> origin.contains("*") || origin.equals("null"))) {
            throw new IllegalStateException("CORS_ALLOWED_ORIGINS must contain explicit origins");
        }
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-CSRF-TOKEN", "X-Request-ID"));
        cors.setExposedHeaders(List.of("X-Request-ID", "Retry-After"));
        cors.setAllowCredentials(true);
        cors.setMaxAge(3600L);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }
}

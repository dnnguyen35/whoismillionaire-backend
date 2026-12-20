package com.whoisthegambleking.backend.controller;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.service.QuestionImportService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CatalogAccessIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:catalog-access-" + UUID.randomUUID();
    private static final String TEST_SECRET_KEY = generatedTestSecret();
    private static final String ADMIN_PATH = "/api/admin/questions";
    private final MockMvc mvc;
    private final JdbcTemplate jdbc;
    private final QuestionImportService importer;
    private final SecretKey key;
    private final SecurityProperties security;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    CatalogAccessIntegrationTest(MockMvc mvc, JdbcTemplate jdbc, QuestionImportService importer,
            SecretKey key, SecurityProperties security) {
        this.mvc = mvc;
        this.jdbc = jdbc;
        this.importer = importer;
        this.key = key;
        this.security = security;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration {
        @Bean
        @Primary
        Clock accessTestClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        // Generate a per-class 512-bit test secret so HS384/512 signatures can be valid
        // for this same key while the production decoder must still reject their algorithms.
        registry.add("app.security.secret-key", () -> TEST_SECRET_KEY);
        registry.add("app.security.issuer", () -> "catalog-access-test");
        registry.add("app.security.audience", () -> "catalog-access-web");
    }

    @BeforeEach
    void seedOnlyThisTestDatabase() {
        String actualUrl = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL());
        assertThat(actualUrl).isEqualTo(DATABASE_URL);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        jdbc.update("DELETE FROM question_versions");
        jdbc.update("DELETE FROM questions");
        jdbc.update("DELETE FROM subcategories");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM admin_audit_logs");
        var first = importer.importJson(json.writeValueAsBytes(List.of(row("Q_ACCESS", "Historical private question?"))), false, "fixture-admin");
        assertThat(first.created()).isEqualTo(1);
        var second = importer.importJson(json.writeValueAsBytes(List.of(row("Q_ACCESS", "Current private question?"))), false, "fixture-admin");
        assertThat(second.updated()).isEqualTo(1);
        assertThat(second.errors()).isEmpty();
    }

    @ParameterizedTest(name = "{0}: {1} {2}")
    @MethodSource("deniedRequests")
    void blocksEveryAdminRouteWithoutWritingOrDisclosingQuestionData(String role, String method, String path) throws Exception {
        var before = snapshot();
        var request = adminRequest(method, path);
        if (!role.equals("ANONYMOUS")) request.header(HttpHeaders.AUTHORIZATION, bearer(List.of(role)));

        var result = mvc.perform(request).andReturn();

        assertError(result, role.equals("ANONYMOUS") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> deniedRequests() {
        return Stream.of("ANONYMOUS", "PLAYER").flatMap(role -> Stream.of(
                Arguments.of(role, "GET", ADMIN_PATH),
                Arguments.of(role, "GET", ADMIN_PATH + "/Q_ACCESS"),
                Arguments.of(role, "GET", ADMIN_PATH + "/Q_ACCESS/versions"),
                Arguments.of(role, "PUT", ADMIN_PATH + "/Q_ACCESS"),
                Arguments.of(role, "PATCH", ADMIN_PATH + "/Q_ACCESS/status"),
                Arguments.of(role, "POST", ADMIN_PATH + "/import")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ANONYMOUS", "PLAYER", "ADMIN"})
    void publicCategoriesContainOnlyCatalogFieldsForEveryPrincipal(String role) throws Exception {
        var before = snapshot();
        var request = get("/api/question-categories");
        if (!role.equals("ANONYMOUS")) request.header(HttpHeaders.AUTHORIZATION, bearer(List.of(role)));
        var result = mvc.perform(request).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").doesNotExist()).andReturn();
        var body = json.readValue(result.getResponse().getContentAsByteArray(), Map.class);
        assertThat(body.keySet()).isEqualTo(Set.of("data", "error", "traceId"));
        var categories = (List<?>) body.get("data");
        assertThat(categories).hasSize(1);
        for (Object item : categories) {
            var category = (Map<?, ?>) item;
            assertThat(category.keySet()).isEqualTo(Set.of("id", "code", "subcategories"));
            assertThat(category.get("code")).isEqualTo("VIETNAMESE_GAMES");
            var subcategories = (List<?>) category.get("subcategories");
            assertThat(subcategories).hasSize(1);
            for (Object child : subcategories) {
                var subcategory = (Map<?, ?>) child;
                assertThat(subcategory.keySet()).isEqualTo(Set.of("id", "code"));
                assertThat(subcategory.get("code")).isEqualTo("BA_CAY");
            }
        }
        assertTraceAndStateless(result);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/Q_ACCESS", "/Q_ACCESS/versions"})
    void adminCanReadProtectedQuestionAndHistoryDtos(String suffix) throws Exception {
        var before = snapshot();
        var result = mvc.perform(get(ADMIN_PATH + suffix).header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.error").doesNotExist()).andReturn();
        if (suffix.equals("/Q_ACCESS")) {
            mvcResultJson(result, "$.data.version", 2);
            mvcResultJson(result, "$.data.question", "Current private question?");
            mvcResultJson(result, "$.data.correctAnswer", "B");
        } else {
            mvcResultJson(result, "$.data.totalElements", suffix.isEmpty() ? 1 : 2);
            mvcResultJson(result, "$.data.content[0].version", 2);
            mvcResultJson(result, "$.data.content[0].correctAnswer", "B");
        }
        assertTraceAndStateless(result);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void adminCanChangeStatusAndAuditUsesJwtSubject() throws Exception {
        jdbc.update("UPDATE questions SET status = 'DRAFT' WHERE source_id = 'Q_ACCESS'");
        var versionsBefore = snapshot().get("question_versions");
        var result = mvc.perform(adminRequest("PATCH", ADMIN_PATH + "/Q_ACCESS/status")
                        .header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE")).andReturn();

        assertThat(jdbc.queryForObject("SELECT status FROM questions WHERE source_id = 'Q_ACCESS'", String.class)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForList("SELECT actor_id FROM admin_audit_logs WHERE action = 'QUESTION_STATUS_CHANGED'", String.class))
                .containsExactly("019b0000-0000-7000-8000-000000000003");
        assertThat(snapshot().get("question_versions")).isEqualTo(versionsBefore);
        assertTraceAndStateless(result);
    }

    @Test
    void adminCanUpdateContentAndAuditUsesJwtSubject() throws Exception {
        var oldVersions = snapshot().get("question_versions");
        var result = mvc.perform(adminRequest("PUT", ADMIN_PATH + "/Q_ACCESS")
                        .header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.updated").value(1)).andReturn();

        assertThat(jdbc.queryForObject("SELECT current_version FROM questions WHERE source_id = 'Q_ACCESS'", Integer.class)).isEqualTo(3);
        assertThat(snapshot().get("question_versions")).hasSize(3).containsAll(oldVersions);
        assertThat(jdbc.queryForList("SELECT actor_id FROM admin_audit_logs WHERE actor_id <> 'fixture-admin'", String.class))
                .containsExactly("019b0000-0000-7000-8000-000000000003");
        assertTraceAndStateless(result);
    }

    @Test
    void missingRoleCannotAuthenticateAdminRequest() throws Exception {
        var before = snapshot();
        var result = mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, bearer(List.of()))).andReturn();
        assertError(result, ErrorCode.INVALID_TOKEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void authenticationDoesNotCarryOverToRequestWithoutBearerToken() throws Exception {
        var before = snapshot();
        var authenticated = mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN"))))
                .andExpect(status().isOk()).andReturn();
        assertTraceAndStateless(authenticated);
        var unauthenticated = mvc.perform(get(ADMIN_PATH).cookie(new Cookie("JSESSIONID", "untrusted-session"))).andReturn();
        assertError(unauthenticated, ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEFAULT", "true", "false"})
    void uploadsSyntheticArrayWithDefaultCommitAndExplicitPreview(String preview) throws Exception {
        byte[] bank;
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream(
                "/fixtures/question-import-sample.json"))) {
            bank = input.readAllBytes();
        }
        var before = snapshot();
        boolean isPreview = preview.equals("true");
        var result = mvc.perform(upload(bank, preview)).andExpect(status().isOk()).andReturn();
        assertImportReport(result, isPreview, !isPreview, 3, 3, 0, 0);
        jsonPath("$.error").doesNotExist().match(result);
        jsonPath("$.data.errors").isEmpty().match(result);
        if (isPreview) {
            assertThat(snapshot()).isEqualTo(before);
        } else {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM questions", Long.class)).isEqualTo(4);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_versions", Long.class)).isEqualTo(5);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Long.class)).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subcategories", Long.class)).isEqualTo(4);
            assertThat(snapshot().get("question_versions")).containsAll(before.get("question_versions"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM questions WHERE source_id <> 'Q_ACCESS' AND status = 'ACTIVE'", Long.class))
                    .isEqualTo(3);
            assertThat(jdbc.queryForList("SELECT summary FROM admin_audit_logs WHERE actor_id = '019b0000-0000-7000-8000-000000000003'", String.class))
                    .containsExactly("created=3,updated=0,skipped=0");
        }
        assertTraceAndStateless(result);
    }

    @Test
    void mixedUploadPreviewAndCommitAgreeAndRepeatedCommitSkipsAllRows() throws Exception {
        var unchanged = row("Q_SKIP", "Unchanged question?");
        importer.importJson(json.writeValueAsBytes(List.of(unchanged)), false, "fixture-admin");
        var before = snapshot();
        byte[] file = json.writeValueAsBytes(List.of(row("Q_NEW", "New question?"),
                row("Q_ACCESS", "Changed question via upload?"), unchanged));
        var preview = mvc.perform(upload(file, "true")).andExpect(status().isOk()).andReturn();
        assertImportReport(preview, true, false, 3, 1, 1, 1);
        assertThat(snapshot()).isEqualTo(before);

        var committed = mvc.perform(upload(file, "false")).andExpect(status().isOk()).andReturn();
        assertImportReport(committed, false, true, 3, 1, 1, 1);
        var after = snapshot();
        assertThat(after.get("questions")).hasSize(3);
        assertThat(after.get("question_versions")).hasSize(5).containsAll(before.get("question_versions"));
        assertThat(jdbc.queryForObject("SELECT current_version FROM questions WHERE source_id = 'Q_ACCESS'", Integer.class)).isEqualTo(3);
        var repeated = mvc.perform(upload(file, "false")).andExpect(status().isOk()).andReturn();
        assertImportReport(repeated, false, true, 3, 0, 0, 3);
        var afterRetry = snapshot();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions")) {
            assertThat(afterRetry.get(table)).isEqualTo(after.get(table));
        }
        assertThat(jdbc.queryForList("SELECT summary FROM admin_audit_logs WHERE actor_id = '019b0000-0000-7000-8000-000000000003'", String.class))
                .containsExactlyInAnyOrder("created=1,updated=1,skipped=1", "created=0,updated=0,skipped=3");
    }

    @ParameterizedTest(name = "{0}, preview={1}")
    @MethodSource("invalidUploads")
    void validationReportUses200ForPreviewOr422ForCommitWithoutWrites(String name, String preview,
            byte[] file, int total, int index, String field) throws Exception {
        var before = snapshot();
        boolean isPreview = preview.equals("true");
        var result = mvc.perform(upload(file, preview)).andExpect(status().is(isPreview ? 200 : 422)).andReturn();
        assertImportReport(result, isPreview, false, total, 0, 0, 0);
        jsonPath("$.data.errors[0].index").value(index).match(result);
        jsonPath("$.data.errors[0].field").value(field).match(result);
        jsonPath("$.data.errors[0].message").isNotEmpty().match(result);
        if (isPreview) {
            jsonPath("$.error").doesNotExist().match(result);
        } else {
            jsonPath("$.error.errorCode").value(ErrorCode.IMPORT_VALIDATION_FAILED.name()).match(result);
            jsonPath("$.error.message").value(ErrorCode.IMPORT_VALIDATION_FAILED.getMessage()).match(result);
        }
        assertTraceAndStateless(result);
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidUploads() {
        var mapper = JsonMapper.builder().build();
        byte[] blank = mapper.writeValueAsBytes(List.of(row("Q_NEW", "Valid row before error?"), row("Q_BAD", " ")));
        byte[] duplicate = mapper.writeValueAsBytes(List.of(row("Q_NEW", "Valid row?"), row(" Q_NEW ", "Duplicate?")));
        return Stream.of("true", "false").flatMap(preview -> Stream.of(
                Arguments.of("blank question", preview, blank, 2, 1, "question"),
                Arguments.of("duplicate source", preview, duplicate, 2, 1, "id"),
                Arguments.of("empty array", preview, "[]".getBytes(StandardCharsets.UTF_8), 0, -1, "file"),
                Arguments.of("null document", preview, "null".getBytes(StandardCharsets.UTF_8), 0, -1, "file")));
    }

    @ParameterizedTest(name = "{0}, preview={1}")
    @MethodSource("malformedUploads")
    void malformedFilesReturn400WithoutWriting(String name, String preview, String file) throws Exception {
        var before = snapshot();
        var result = mvc.perform(upload(file.getBytes(StandardCharsets.UTF_8), preview)).andReturn();
        assertError(result, ErrorCode.INVALID_JSON);
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> malformedUploads() {
        return Stream.of("true", "false").flatMap(preview -> Stream.of(
                Arguments.of("empty file", preview, ""),
                Arguments.of("truncated JSON", preview, "[{"),
                Arguments.of("duplicate JSON key", preview, "[{\"id\":\"Q1\",\"id\":\"Q2\"}]"),
                Arguments.of("unknown field", preview, "[{\"unexpected\":true}]")));
    }

    @Test
    void oversizedUploadReturns413WithoutWriting() throws Exception {
        var before = snapshot();
        var result = mvc.perform(upload(new byte[10 * 1024 * 1024 + 1], "false")).andReturn();
        assertError(result, ErrorCode.FILE_TOO_LARGE);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void exactSizeLimitIsParsedRatherThanRejectedAsTooLarge() throws Exception {
        var before = snapshot();
        // Exactly 10 MiB is within the service limit, but these bytes are invalid JSON.
        var result = mvc.perform(upload(new byte[10 * 1024 * 1024], "false")).andReturn();
        assertError(result, ErrorCode.INVALID_JSON);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"MISSING", "wrongPart"})
    void missingOrWrongFilePartReturns400(String part) throws Exception {
        var before = snapshot();
        var request = multipart(ADMIN_PATH + "/import");
        if (!part.equals("MISSING")) request.file(new MockMultipartFile(part, "questions.json", "application/json", "[]".getBytes(StandardCharsets.UTF_8)));
        var result = mvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN")))).andReturn();
        assertError(result, ErrorCode.INVALID_REQUEST);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void invalidPreviewParameterReturns400WithoutWriting() throws Exception {
        var before = snapshot();
        var result = mvc.perform(upload(json.writeValueAsBytes(List.of(row())), "invalid-boolean")).andReturn();
        assertError(result, ErrorCode.INVALID_REQUEST);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void nonMultipartUploadReturns415WithoutWriting() throws Exception {
        var before = snapshot();
        var result = mvc.perform(post(ADMIN_PATH + "/import").contentType(MediaType.APPLICATION_JSON).content("[]")
                        .header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN"))))
                .andExpect(status().isUnsupportedMediaType()).andReturn();
        assertError(result, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("invalidJwtRequests")
    void invalidJwtReturns401BeforeReadOrWrite(String variant, String method) throws Exception {
        var before = snapshot();
        var request = method.equals("GET") ? get(ADMIN_PATH) : adminRequest("PATCH", ADMIN_PATH + "/Q_ACCESS/status");
        var token = invalidToken(variant);
        var result = mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();

        assertError(result, ErrorCode.INVALID_TOKEN);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(token, "signature", "issuer", "JWTClaimsSet");
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidJwtRequests() {
        // Decode details are covered by SecurityConfigurationTest and
        // PlayerPrincipalConverterTest; exercise filter wiring on read and mutation.
        return Stream.of(Arguments.of("wrongSignature", "GET"),
                Arguments.of("exactExpiry", "PATCH"), Arguments.of("wrongExpiryType", "GET"));
    }

    @Test
    void malformedPrincipalCannotReachMutationOrWriteAudit() throws Exception {
        var before = snapshot();
        var claims = validClaims().claim("principalType", "GUEST").build();
        var result = mvc.perform(adminRequest("PATCH", ADMIN_PATH + "/Q_ACCESS/status")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + signedToken(JWSAlgorithm.HS256, claims))).andReturn();
        assertError(result, ErrorCode.INVALID_TOKEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    private String invalidToken(String variant) throws Exception {
        var claims = validClaims();
        switch (variant) {
            case "exactExpiry" -> claims.expirationTime(Date.from(NOW));
            case "wrongExpiryType" -> claims.claim("exp", "not-a-timestamp");
            case "wrongSignature" -> {
                byte[] otherKey = key.getEncoded().clone();
                otherKey[0] ^= 1;
                var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
                jwt.sign(new MACSigner(otherKey));
                return jwt.serialize();
            }
            default -> throw new IllegalArgumentException(variant);
        }
        return signedToken(JWSAlgorithm.HS256, claims.build());
    }

    @Test
    void legacyUuidSubjectIsAccepted() throws Exception {
        var before = snapshot();
        var claims = validClaims().subject("c079e6bf-444c-4f13-993f-f769019f8cc6");
        var result = mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + signedToken(JWSAlgorithm.HS256, claims.build())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1)).andReturn();
        assertTraceAndStateless(result);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void jwtInQueryOrCookieDoesNotAuthenticateAdminRequest() throws Exception {
        var before = snapshot();
        var token = signedToken(JWSAlgorithm.HS256, validClaims().build());
        var query = mvc.perform(get(ADMIN_PATH).param("access_token", token)).andReturn();
        assertError(query, ErrorCode.UNAUTHENTICATED);
        var cookie = mvc.perform(get(ADMIN_PATH).cookie(new Cookie("access_token", token))).andReturn();
        assertError(cookie, ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer ", "Bearer invalid$token", "Bearer one two"})
    void malformedBearerHeaderReturnsStable401(String header) throws Exception {
        var before = snapshot();
        var result = mvc.perform(get(ADMIN_PATH).header(HttpHeaders.AUTHORIZATION, header)).andReturn();
        assertError(result, ErrorCode.INVALID_TOKEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    private JWTClaimsSet.Builder validClaims() {
        return new JWTClaimsSet.Builder().issuer(security.issuer()).audience(security.audience())
                .subject("019b0000-0000-7000-8000-000000000003").issueTime(Date.from(NOW)).notBeforeTime(Date.from(NOW.minusSeconds(1)))
                .expirationTime(Date.from(NOW.plusSeconds(900))).claim("roles", List.of("ADMIN"))
                .claim("principalType", "ACCOUNT")
                .claim("accountId", "019b0000-0000-7000-8000-000000000004")
                .claim("authSessionId", "019b0000-0000-7000-8000-000000000005");
    }

    private String signedToken(JWSAlgorithm algorithm, JWTClaimsSet claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(algorithm), claims);
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }

    private static String generatedTestSecret() {
        byte[] bytes = new byte[64];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private AbstractMockHttpServletRequestBuilder<?> upload(byte[] file, String preview) throws Exception {
        var request = multipart(ADMIN_PATH + "/import").file(new MockMultipartFile("file", "questions.json",
                MediaType.APPLICATION_JSON_VALUE, file));
        if (!preview.equals("DEFAULT")) request.param("preview", preview);
        return request.header(HttpHeaders.AUTHORIZATION, bearer(List.of("ADMIN")));
    }

    private void assertImportReport(MvcResult result, boolean preview, boolean applied, int total,
            int created, int updated, int skipped) throws Exception {
        jsonPath("$.data.preview").value(preview).match(result);
        jsonPath("$.data.applied").value(applied).match(result);
        jsonPath("$.data.total").value(total).match(result);
        jsonPath("$.data.created").value(created).match(result);
        jsonPath("$.data.updated").value(updated).match(result);
        jsonPath("$.data.skipped").value(skipped).match(result);
    }

    private AbstractMockHttpServletRequestBuilder<?> adminRequest(String method, String path) {
        return switch (method) {
            case "GET" -> get(path);
            case "PUT" -> put(path).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(row("Q_ACCESS", "Edited by HTTP admin?")));
            case "PATCH" -> patch(path).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}");
            case "POST" -> multipart(path).file(new MockMultipartFile("file", "questions.json",
                    MediaType.APPLICATION_JSON_VALUE, json.writeValueAsBytes(List.of(row("Q_NEW", "New question?")))))
                    .param("preview", "false");
            default -> throw new IllegalArgumentException(method);
        };
    }

    private String bearer(List<String> roles) throws Exception {
        var claims = validClaims().claim("roles", roles).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(key));
        return "Bearer " + jwt.serialize();
    }

    private void mvcResultJson(MvcResult result, String path, Object expected) throws Exception {
        jsonPath(path).value(expected).match(result);
    }

    private void assertError(MvcResult result, ErrorCode code) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(code.getStatus().value());
        content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON).match(result);
        jsonPath("$.data").doesNotExist().match(result);
        jsonPath("$.error.errorCode").value(code.name()).match(result);
        jsonPath("$.error.message").value(code.getMessage()).match(result);
        jsonPath("$.error.details").isEmpty().match(result);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("private question", "correctAnswer", "explanation");
        assertTraceAndStateless(result);
    }

    private void assertTraceAndStateless(MvcResult result) throws Exception {
        var requestId = result.getResponse().getHeader("X-Request-ID");
        assertThat(requestId).isNotBlank();
        assertThat(UUID.fromString(requestId)).isNotNull();
        jsonPath("$.traceId").value(requestId).match(result);
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions", "admin_audit_logs")) {
            rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return rows;
    }
}

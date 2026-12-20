package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Separate H2 context is required to verify disabled auto-configuration, not just deny a registered route. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:openapi-disabled;DB_CLOSE_DELAY=-1",
        "springdoc.api-docs.enabled=false", "springdoc.swagger-ui.enabled=false"})
class OpenApiDisabledIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private RequestMappingHandlerMapping mappings;
    @Override protected String expectedDatabaseUrl() { return "jdbc:h2:mem:openapi-disabled"; }

    @Test void disabledGeneratorsRegisterNoSpecOrUiControllersAndDocumentationResourcesRemainDenied() throws Exception {
        assertThat(mappings.getHandlerMethods().keySet()).allSatisfy(mapping ->
                assertThat(mapping.getPatternValues()).noneMatch(path -> path.startsWith("/v3/api-docs") || path.startsWith("/swagger-ui")));
        var before = snapshot(); clearInvocations(redis);
        for (String path : List.of("/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/swagger-config", "/swagger-ui.html", "/swagger-ui/index.html", "/swagger-ui/swagger-ui.css")) {
            var result = mvc.perform(get(path)).andExpect(status().isUnauthorized()).andReturn();
            assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo("UNAUTHENTICATED");
        }
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
        mvc.perform(get("/api/question-categories")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/statistics")).andExpect(status().isUnauthorized());
    }
}

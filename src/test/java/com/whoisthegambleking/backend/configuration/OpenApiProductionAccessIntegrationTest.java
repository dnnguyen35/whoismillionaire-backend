package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Deliberately enabled generators in a mixed-profile disposable H2 context must still be inaccessible. */
@ActiveProfiles({"test", "prod"})
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:openapi-prod-guard;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        // Public fixture settings only, not real production configuration or credentials.
        "app.security.secret-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "app.security.issuer=openapi-fixture", "app.security.audience=openapi-fixture",
        "app.security.allowed-origins=https://ui.example.invalid", "app.auth.cookies.secure=true",
        "app.password-recovery.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "app.password-recovery.reset-url=https://ui.example.invalid/reset-password",
        "app.rate-limit.namespace=gambleking:test:openapi:rate", "app.rate-limit.redis.host=127.0.0.1",
        "springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true"})
class OpenApiProductionAccessIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private RequestMappingHandlerMapping mappings;
    @Override protected String expectedDatabaseUrl() { return "jdbc:h2:mem:openapi-prod-guard"; }

    @Test void productionProfileOverridesLocalAccessEvenWhenGeneratorsAreExplicitlyForcedOnAndCallerIsAdmin() throws Exception {
        assertThat(mappings.getHandlerMethods().keySet()).anySatisfy(mapping ->
                assertThat(mapping.getPatternValues()).contains("/v3/api-docs"));
        var admin = new TransactionTemplate(transactions).execute(tx -> {
            var account = new Account("docs-admin@example.test", "fixture-hash", AccountRole.ADMIN, NOW);
            entities.persist(account);
            var player = new Player("Docs admin", AvatarCode.AVATAR_01, NOW); player.linkAccount(account, NOW); entities.persist(player);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600)); entities.persist(family); entities.flush();
            return "Bearer " + accessTokens.issue(player, family).value();
        });
        clearInvocations(redis); var before = snapshot();
        for (String path : List.of("/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/swagger-config", "/swagger-ui.html", "/swagger-ui/index.html", "/swagger-ui/swagger-ui.css")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            var result = mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, admin)).andExpect(status().isForbidden()).andReturn();
            assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo("FORBIDDEN");
        }
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
        mvc.perform(get("/api/admin/statistics").header(HttpHeaders.AUTHORIZATION, admin)).andExpect(status().isOk());
    }
}

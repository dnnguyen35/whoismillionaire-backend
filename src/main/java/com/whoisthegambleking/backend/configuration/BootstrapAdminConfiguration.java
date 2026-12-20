package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.AdminBootstrapService;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.bootstrap-admin.enabled", havingValue = "true")
public class BootstrapAdminConfiguration {
    @Bean
    ApplicationRunner bootstrapAdminRunner(AdminBootstrapService bootstrap, Environment environment) {
        return arguments -> bootstrap.bootstrap(environment.getRequiredProperty("app.bootstrap-admin.email"),
                environment.getRequiredProperty("app.bootstrap-admin.password"),
                environment.getProperty("app.bootstrap-admin.nickname", "Administrator"));
    }
}

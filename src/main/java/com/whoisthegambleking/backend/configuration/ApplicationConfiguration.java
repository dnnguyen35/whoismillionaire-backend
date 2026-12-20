package com.whoisthegambleking.backend.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.security.SecureRandom;
import java.time.Clock;

@Configuration
@org.springframework.boot.context.properties.EnableConfigurationProperties(PasswordRecoveryProperties.class)
public class ApplicationConfiguration {
    @Bean
    Clock clock() { return Clock.systemUTC(); }

    @Bean
    SecureRandom refreshCredentialRandom() { return new SecureRandom(); }
}

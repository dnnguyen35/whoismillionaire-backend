package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.FixedChallengeRuleService;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.security.SecureRandom;
import java.time.Clock;

@Configuration
@org.springframework.boot.context.properties.EnableConfigurationProperties(PasswordRecoveryProperties.class)
public class ApplicationConfiguration {
    @Bean
    ApplicationRunner fixedChallengeRuleRunner(FixedChallengeRuleService rules) {
        return arguments -> rules.initialize();
    }

    @Bean
    Clock clock() { return Clock.systemUTC(); }

    @Bean
    SecureRandom refreshCredentialRandom() { return new SecureRandom(); }
}

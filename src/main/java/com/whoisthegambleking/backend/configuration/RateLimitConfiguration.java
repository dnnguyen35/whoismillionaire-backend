package com.whoisthegambleking.backend.configuration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfiguration {
    @Bean
    @Primary
    RedisScript<List> rateLimitScript() {
        var script = new DefaultRedisScript<List>();
        script.setLocation(new ClassPathResource("redis/rate-limit.lua"));
        script.setResultType(List.class);
        return script;
    }
    @Bean
    RedisScript<List> pendingSignupScript() {
        var script = new DefaultRedisScript<List>();
        script.setLocation(new ClassPathResource("redis/pending-signup.lua"));
        script.setResultType(List.class);
        return script;
    }
}

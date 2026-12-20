package com.whoisthegambleking.backend.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import static org.mockito.Mockito.mock;

/** Test-classpath configuration discovered by the application's component scan.
 * All test-profile Spring contexts use this offline boundary, never a Redis socket.
 * The opt-in real Redis profile must use a distinct Spring profile in F11.4c. */
@Configuration(proxyBeanMethods = false)
@Profile("test")
public class OfflineRedisConfiguration {
    @Bean
    RedisConnectionFactory redisConnectionFactory() {
        return mock(RedisConnectionFactory.class);
    }
}

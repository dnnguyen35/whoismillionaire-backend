package com.whoisthegambleking.backend.configuration;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

@Configuration(proxyBeanMethods = false)
@Profile("!test")
public class RedisConnectionConfiguration {
    @Bean(destroyMethod = "shutdown")
    ClientResources rateLimitClientResources(RateLimitProperties properties) {
        var redis = properties.redis();
        return DefaultClientResources.builder().ioThreadPoolSize(redis.ioThreads())
                .computationThreadPoolSize(redis.computationThreads()).build();
    }

    @Bean
    LettuceConnectionFactory redisConnectionFactory(RateLimitProperties properties, ClientResources clientResources) {
        var redis = properties.redis();
        var server = new RedisStandaloneConfiguration(redis.host(), redis.port());
        server.setDatabase(redis.database());
        if (redis.username() != null && !redis.username().isBlank()) server.setUsername(redis.username());
        if (redis.password() != null && !redis.password().isEmpty()) server.setPassword(redis.password());
        var options = ClientOptions.builder()
                .socketOptions(SocketOptions.builder().connectTimeout(redis.connectTimeout()).build())
                .requestQueueSize(redis.requestQueueSize())
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build();
        var client = LettuceClientConfiguration.builder().clientResources(clientResources)
                .clientOptions(options).commandTimeout(redis.commandTimeout());
        if (redis.sslEnabled()) client.useSsl();
        var factory = new LettuceConnectionFactory(server, client.build());
        // Create the reusable client at startup; open a socket only on a real command.
        factory.setEagerInitialization(false);
        return factory;
    }
}

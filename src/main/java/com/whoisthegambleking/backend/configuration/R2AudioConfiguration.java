package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.service.AudioValidationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AudioStorageProperties.class)
public class R2AudioConfiguration {
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "app.audio-storage", name = "enabled", havingValue = "true")
    static class Enabled {
        @Bean(destroyMethod = "close")
        S3Client r2S3Client(AudioStorageProperties properties) {
            return S3Client.builder().endpointOverride(properties.endpointUri()).region(Region.of("auto"))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                            properties.accessKeyId(), properties.secretAccessKey())))
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).chunkedEncodingEnabled(false).build())
                    .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(properties.connectTimeout())
                            .socketTimeout(properties.readTimeout()))
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                    .overrideConfiguration(builder -> builder.apiCallTimeout(properties.apiTimeout())
                            .apiCallAttemptTimeout(properties.apiTimeout()).retryPolicy(policy -> policy.numRetries(0)))
                    .build();
        }

        @Bean(destroyMethod = "close")
        S3Presigner r2Presigner(AudioStorageProperties properties) {
            return S3Presigner.builder().endpointOverride(properties.endpointUri()).region(Region.of("auto"))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                            properties.accessKeyId(), properties.secretAccessKey())))
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build();
        }

        @Bean
        R2AudioStorage r2AudioStorage(S3Client client, S3Presigner presigner, AudioStorageProperties properties,
                                    AudioValidationService validation, Clock clock) {
            return new R2AudioStorage(client, presigner, properties, validation, clock);
        }
    }
}

package com.prestigeplanner.user.config;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

@Configuration
public class StorageConfig {
    @Bean
    S3Client kycS3Client(@Value("${prestigeplanner.user.storage.endpoint}") String endpoint,
                         @Value("${prestigeplanner.user.storage.region}") String region,
                         @Value("${prestigeplanner.user.storage.access-key}") String accessKey,
                         @Value("${prestigeplanner.user.storage.secret-key}") String secretKey,
                         @Value("${prestigeplanner.user.storage.force-path-style}") boolean pathStyle) {
        return S3Client.builder().endpointOverride(URI.create(endpoint)).region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(pathStyle).build()).build();
    }
}

package com.eventhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "app.jwt")
@Getter
@Setter
public class JwtConfig {
    private String secret;
    private long accessTokenExpiry; // in seconds
    private long refreshTokenExpiry; // in seconds
    private String jwksUri;
    private String issuer;
}

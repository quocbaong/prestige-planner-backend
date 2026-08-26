package com.prestigeplanner.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ThymeleafConfig {
    @Bean
    ThymeleafTemporalDialect thymeleafTemporalDialect() {
        return new ThymeleafTemporalDialect();
    }
}

package com.prestigeplanner.ticket.config;

import com.cloudinary.Cloudinary;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Map;

@Configuration
public class StaticQrConfiguration {
    @Bean
    Cloudinary cloudinary(Environment environment) {
        return new Cloudinary(
                Map.of(
                        "cloud_name",
                                environment.getProperty(
                                        "prestigeplanner.ticket.storage.cloud-name", ""),
                        "api_key",
                                environment.getProperty(
                                        "prestigeplanner.ticket.storage.api-key", ""),
                        "api_secret",
                                environment.getProperty(
                                        "prestigeplanner.ticket.storage.api-secret", "")));
    }
}

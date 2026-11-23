package com.prestigeplanner.marketplace;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class MarketplaceServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(MarketplaceServiceApplication.class, args);
    }

    /**
     * Marketplace columns are zone-less and hold the JVM's wall-clock time. Sent as-is ("2026-11-23T18:19:26"),
     * a browser reads them as its own local time and shifts them by the UTC offset, so every LocalDateTime
     * leaves as an instant ("...Z"). Jackson still reads "...Z" back into a LocalDateTime.
     */
    @Bean
    Jackson2ObjectMapperBuilderCustomizer zonedLocalDateTimes() {
        return builder -> builder.serializerByType(LocalDateTime.class, new JsonSerializer<LocalDateTime>() {
            @Override
            public void serialize(LocalDateTime value, JsonGenerator out, SerializerProvider provider) throws IOException {
                out.writeString(value.atZone(ZoneId.systemDefault()).toInstant().toString());
            }
        });
    }
}

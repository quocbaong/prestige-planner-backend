package com.prestigeplanner.event.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.repository.EventMediaRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

/**
 * Reproduction harness for the H10 claim "a user creating an event with an image never gets the
 * image back". It drives the real controller through the real security chain against a real
 * PostgreSQL, because the failure mode under suspicion (an image that uploads but comes back
 * corrupt or 404) lives in the multipart -> bytea -> byte[] round trip and in the RBAC on the
 * organizer route, neither of which a mocked slice would exercise.
 */
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@AutoConfigureMockMvc
@SpringBootTest(
        classes = EventServiceApplication.class,
        properties = {
            "spring.jpa.hibernate.ddl-auto=validate",
            "spring.flyway.enabled=true",
            "prestigeplanner.event.outbox.enabled=false",
            "prestigeplanner.event.metrics-consumer.enabled=false",
            "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:9999/jwks"
        })
class EventMediaIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("event_db")
            .withUsername("event_owner")
            .withPassword("event_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired EventMediaRepository media;

    @Test
    void organizerUploadsImageAndDownloadReturnsTheExactSameBytes() throws Exception {
        UUID owner = UUID.randomUUID();
        // A real PNG signature plus payload: an @Lob/oid mapping or a text column would mangle
        // non-UTF-8 bytes, so byte equality is the assertion that actually proves the storage.
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, (byte) 0xFF, (byte) 0xFE, 7};
        MockMultipartFile file = new MockMultipartFile("file", "cover.png", "image/png", png);

        String body = mvc.perform(
                        multipart("/api/v1/organizer/event-media")
                                .file(file)
                                .with(
                                        jwt().jwt(j -> j.claim("userId", owner.toString()))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ORGANIZER"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("/api/v1/events/media/")))
                .andReturn()
                .getResponse()
                .getContentAsString();

        // CreateEventPage stores this exact string as thumbnailUrl and the browser later requests
        // it from an <img> tag carrying no Authorization header, so the download has to be public
        // and byte-exact.
        String url = JsonPath.read(body, "$.url");
        byte[] downloaded = mvc.perform(get(url))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("Cache-Control", "public, max-age=31536000, immutable"))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();

        assertThat(downloaded).isEqualTo(png);
        assertThat(media.count()).isEqualTo(1);
    }

    @Test
    void uploadRequiresAnOrganizerAndRejectsNonImages() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "cover.png", "image/png", new byte[] {1});

        mvc.perform(multipart("/api/v1/organizer/event-media").file(file))
                .andExpect(status().isUnauthorized());

        mvc.perform(
                        multipart("/api/v1/organizer/event-media")
                                .file(file)
                                .with(
                                        jwt().jwt(j -> j.claim("userId", UUID.randomUUID().toString()))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ATTENDEE"))))
                .andExpect(status().isForbidden());

        MockMultipartFile text =
                new MockMultipartFile("file", "notes.txt", "text/plain", "nope".getBytes());
        mvc.perform(
                        multipart("/api/v1/organizer/event-media")
                                .file(text)
                                .with(
                                        jwt().jwt(j -> j.claim("userId", UUID.randomUUID().toString()))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ORGANIZER"))))
                .andExpect(status().isBadRequest());

        assertThat(media.count()).isZero();
    }
}

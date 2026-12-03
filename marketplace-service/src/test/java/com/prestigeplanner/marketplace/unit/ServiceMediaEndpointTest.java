package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.controller.ServiceMediaController;
import com.prestigeplanner.marketplace.entity.ServiceMedia;
import com.prestigeplanner.marketplace.repository.ServiceMediaRepository;
import com.prestigeplanner.marketplace.security.TrustedIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ServiceMediaEndpointTest {
    private static final String UPLOAD = "/api/v1/marketplace/vendor/service-media";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    private final ServiceMediaRepository media = mock(ServiceMediaRepository.class);
    private final TrustedIdentity identity = mock(TrustedIdentity.class);
    private final Jwt jwt = mock(Jwt.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        when(identity.require(any())).thenReturn(jwt);
        when(jwt.getClaimAsString("userId")).thenReturn("vendor-1");
        mvc = MockMvcBuilders.standaloneSetup(new ServiceMediaController(media, identity)).build();
    }

    @Test
    void vendorUploadIsStoredAndReturnsPublicUrl() throws Exception {
        when(jwt.getClaimAsString("role")).thenReturn("VENDOR");
        mvc.perform(multipart(UPLOAD).file(new MockMultipartFile("file", "a.png", "image/png", PNG)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("/api/v1/marketplace/media/")));
        ArgumentCaptor<ServiceMedia> saved = ArgumentCaptor.forClass(ServiceMedia.class);
        verify(media).save(saved.capture());
        assertThat(saved.getValue().getOwnerId()).isEqualTo("vendor-1");
        assertThat(saved.getValue().getContentType()).isEqualTo("image/png");
        assertThat(saved.getValue().getData()).isEqualTo(PNG);
    }

    @Test
    void organizerIsForbidden() throws Exception {
        when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER");
        mvc.perform(multipart(UPLOAD).file(new MockMultipartFile("file", "a.png", "image/png", PNG)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(media);
    }

    @Test
    void missingTokenIsUnauthorized() throws Exception {
        when(identity.require(any())).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        mvc.perform(multipart(UPLOAD).file(new MockMultipartFile("file", "a.png", "image/png", PNG)))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(media);
    }

    @Test
    void svgAndNonImagesAreRejected() throws Exception {
        when(jwt.getClaimAsString("role")).thenReturn("VENDOR");
        mvc.perform(multipart(UPLOAD).file(new MockMultipartFile("file", "a.svg", "image/svg+xml", "<svg/>".getBytes())))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart(UPLOAD).file(new MockMultipartFile("file", "a.txt", "text/plain", "x".getBytes())))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart(UPLOAD).file(new MockMultipartFile("file", "a.png", "image/png", new byte[0])))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(media);
    }

    @Test
    void downloadServesStoredBytesWithoutAuthentication() throws Exception {
        UUID id = UUID.randomUUID();
        when(media.findById(id)).thenReturn(Optional.of(ServiceMedia.builder()
                .id(id).ownerId("vendor-1").contentType("image/png").data(PNG).createdAt(Instant.now()).build()));
        mvc.perform(get("/api/v1/marketplace/media/" + id))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(PNG));
        verifyNoInteractions(identity);
    }

    @Test
    void unknownMediaIsNotFound() throws Exception {
        mvc.perform(get("/api/v1/marketplace/media/" + UUID.randomUUID())).andExpect(status().isNotFound());
    }
}

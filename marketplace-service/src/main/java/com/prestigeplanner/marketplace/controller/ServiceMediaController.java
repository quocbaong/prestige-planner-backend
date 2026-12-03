package com.prestigeplanner.marketplace.controller;

import com.prestigeplanner.marketplace.entity.ServiceMedia;
import com.prestigeplanner.marketplace.repository.ServiceMediaRepository;
import com.prestigeplanner.marketplace.security.TrustedIdentity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Service-package images live here rather than in event-service, whose upload endpoint is ORGANIZER-only.
 * The download is public because the marketplace renders these through a plain img tag, without a token.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/marketplace")
public class ServiceMediaController {
    static final long MAX_FILE_SIZE = 5 * 1024 * 1024;
    // Raster formats only: an SVG served publicly from the API origin could carry script.
    private static final Set<String> ALLOWED_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");

    private final ServiceMediaRepository media;
    private final TrustedIdentity identity;

    @PostMapping(value = "/vendor/service-media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, String>> upload(HttpServletRequest request,
                                                      @RequestPart("file") MultipartFile file) throws IOException {
        Jwt jwt = identity.require(request);
        if (!"VENDOR".equals(jwt.getClaimAsString("role"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Image file is required");
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Image file must not exceed 5MB");
        }
        String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase();
        if (!ALLOWED_TYPES.contains(contentType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only JPG, PNG, WEBP or GIF images are supported");
        }

        UUID id = UUID.randomUUID();
        media.save(ServiceMedia.builder()
                .id(id)
                .ownerId(jwt.getClaimAsString("userId"))
                .contentType(contentType)
                .data(file.getBytes())
                .createdAt(Instant.now())
                .build());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("url", "/api/v1/marketplace/media/" + id));
    }

    @GetMapping("/media/{id}")
    public ResponseEntity<byte[]> download(@PathVariable UUID id) {
        ServiceMedia item = media.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Media not found"));
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=31536000, immutable")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(item.getContentType()))
                .body(item.getData());
    }
}

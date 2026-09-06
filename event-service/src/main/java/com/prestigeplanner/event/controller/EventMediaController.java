package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.entity.EventMedia;
import com.prestigeplanner.event.repository.EventMediaRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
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
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class EventMediaController {
    private static final long MAX_FILE_SIZE = 5 * 1024 * 1024;

    private final EventMediaRepository media;

    @PostMapping(value = "/organizer/event-media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Map<String, String>> upload(Authentication authentication,
            @RequestPart("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Image file is required");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Image file must not exceed 5MB");
        }
        String contentType = file.getContentType();
        if (contentType == null || !contentType.toLowerCase().startsWith("image/")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only image files are supported");
        }

        UUID id = UUID.randomUUID();
        media.save(EventMedia.builder()
                .id(id)
                .ownerId(Identity.user(authentication))
                .contentType(contentType)
                .data(file.getBytes())
                .createdAt(Instant.now())
                .build());

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("url", "/api/v1/events/media/" + id));
    }

    @GetMapping("/events/media/{id}")
    ResponseEntity<byte[]> download(@PathVariable UUID id) {
        EventMedia item = media.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Media not found"));
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=31536000, immutable")
                .contentType(MediaType.parseMediaType(item.getContentType()))
                .body(item.getData());
    }
}

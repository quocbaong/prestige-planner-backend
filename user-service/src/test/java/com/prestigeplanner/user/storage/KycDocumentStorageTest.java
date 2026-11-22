package com.prestigeplanner.user.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

class KycDocumentStorageTest {
    private final KycDocumentValidator validator = new KycDocumentValidator();

    @Test
    void acceptsValidSignatures() {
        assertValid("application/pdf", "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));
        assertValid("image/jpeg", new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1});
        assertValid("image/png", new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a});
    }

    @Test
    void rejectsInvalidFilesWithVietnameseBadRequest() {
        assertBad(List.of());
        MultipartFile valid = new MockMultipartFile("document", "a.pdf", "application/pdf", "%PDF-".getBytes(StandardCharsets.US_ASCII));
        assertBad(List.of(valid, valid));
        assertBad(List.of(new MockMultipartFile("document", "renamed.pdf", "application/pdf", new byte[]{0x4d, 0x5a, 0, 0, 0})));
        assertBad(List.of(new MockMultipartFile("document", "a.exe", "application/octet-stream", new byte[]{0x4d, 0x5a})));
        MultipartFile large = mock(MultipartFile.class);
        when(large.getSize()).thenReturn(KycDocumentValidator.MAX_SIZE + 1);
        assertBad(List.of(large));
    }

    @Test
    void createsRandomKeysWithContentTypeExtension() {
        UUID user = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        for (String[] type : new String[][]{{"application/pdf", "pdf"}, {"image/jpeg", "jpg"}, {"image/png", "png"}}) {
            String prefix = "kyc/" + user + "/" + request + "/";
            String key = KycDocumentKeys.create(user, request, type[0]);
            assertTrue(key.startsWith(prefix));
            assertTrue(key.endsWith("." + type[1]));
            UUID.fromString(key.substring(prefix.length(), key.lastIndexOf('.')));
            assertNotEquals(key, KycDocumentKeys.create(user, request, type[0]));
        }
    }

    @Test
    void fakeRoundTripsAndDeletes() throws Exception {
        KycDocumentStorage storage = new InMemoryKycDocumentStorage();
        byte[] bytes = "%PDF-test".getBytes(StandardCharsets.US_ASCII);
        storage.put("key", bytes, "application/pdf");
        try (var document = storage.open("key")) {
            assertArrayEquals(bytes, document.stream().readAllBytes());
            assertEquals("application/pdf", document.contentType());
            assertEquals(bytes.length, document.length());
        }
        storage.delete("key");
        assertThrows(NoSuchElementException.class, () -> storage.open("key"));
    }

    private void assertValid(String contentType, byte[] bytes) {
        MultipartFile file = new MockMultipartFile("document", "file", contentType, bytes);
        assertSame(file, validator.validate(List.of(file)));
    }

    private void assertBad(List<MultipartFile> files) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> validator.validate(files));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertNotNull(ex.getReason());
        assertTrue(ex.getReason().matches(".*[^\\x00-\\x7F].*"));
    }
}

package com.prestigeplanner.user.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Component
public class KycDocumentValidator {
    public static final long MAX_SIZE = 10L * 1024 * 1024;

    public MultipartFile validate(List<MultipartFile> files) {
        if (files == null || files.size() != 1 || files.get(0) == null || files.get(0).isEmpty()) {
            throw badRequest("Vui l\u00f2ng cung c\u1ea5p \u0111\u00fang m\u1ed9t t\u00e0i li\u1ec7u x\u00e1c minh.");
        }
        MultipartFile file = files.get(0);
        if (file.getSize() > MAX_SIZE) throw badRequest("T\u00e0i li\u1ec7u kh\u00f4ng \u0111\u01b0\u1ee3c v\u01b0\u1ee3t qu\u00e1 10MB.");
        String contentType = file.getContentType();
        byte[] signature;
        if ("application/pdf".equals(contentType)) signature = "%PDF-".getBytes(StandardCharsets.US_ASCII);
        else if ("image/jpeg".equals(contentType)) signature = new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff};
        else if ("image/png".equals(contentType)) signature = new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        else throw badRequest("Ch\u1ec9 ch\u1ea5p nh\u1eadn t\u00e0i li\u1ec7u PDF, JPG ho\u1eb7c PNG.");
        try (InputStream stream = file.getInputStream()) {
            if (!Arrays.equals(signature, stream.readNBytes(signature.length))) {
                throw badRequest("N\u1ed9i dung t\u00e0i li\u1ec7u kh\u00f4ng kh\u1edbp v\u1edbi \u0111\u1ecbnh d\u1ea1ng \u0111\u00e3 khai b\u00e1o.");
            }
        } catch (IOException ex) {
            throw badRequest("Kh\u00f4ng th\u1ec3 \u0111\u1ecdc t\u00e0i li\u1ec7u x\u00e1c minh.");
        }
        return file;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

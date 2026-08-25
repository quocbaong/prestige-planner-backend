package com.prestigeplanner.ticket.client;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;

@Component
public final class CloudinaryQrImageStorage implements QrImageStorage {
    private final Cloudinary cloudinary;

    CloudinaryQrImageStorage(Cloudinary cloudinary) {
        this.cloudinary = cloudinary;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public String upload(String storageKey, byte[] pngBytes) throws IOException {
        Map result =
                cloudinary
                        .uploader()
                        .upload(
                                pngBytes,
                                ObjectUtils.asMap(
                                        "public_id", storageKey,
                                        "resource_type", "image",
                                        "format", "png",
                                        "overwrite", true,
                                        "unique_filename", false,
                                        "use_filename", false,
                                        "invalidate", false));
        Object secureUrl = result.get("secure_url");
        if (secureUrl == null || secureUrl.toString().isBlank()) {
            throw new IOException("Cloudinary did not return a secure URL");
        }
        return secureUrl.toString();
    }
}

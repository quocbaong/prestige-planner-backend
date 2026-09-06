package com.prestigeplanner.ticket.qr;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.UUID;

/** Self-contained PNG; no network or storage credentials required. */
@Component
@ConditionalOnProperty(name = "prestigeplanner.ticket.qr.provider", havingValue = "local")
public final class LocalQrImageProvider implements StaticQrImageProvider {
    @Override
    public String generateAndStore(UUID ticketId, String content) {
        if (ticketId == null || content == null || content.isBlank())
            throw new IllegalArgumentException("ticketId and QR content are required");
        try {
            byte[] png = ZxingCloudinaryQrImageProvider.generatePng(content);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to generate local QR image", e);
        }
    }
}

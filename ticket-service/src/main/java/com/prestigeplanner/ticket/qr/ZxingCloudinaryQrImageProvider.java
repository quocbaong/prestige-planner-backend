package com.prestigeplanner.ticket.qr;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.prestigeplanner.ticket.client.QrImageStorage;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;

import javax.imageio.ImageIO;

@Component
@ConditionalOnProperty(
        name = "prestigeplanner.ticket.qr.provider",
        havingValue = "cloudinary",
        matchIfMissing = true)
public final class ZxingCloudinaryQrImageProvider implements StaticQrImageProvider {
    static final int QR_SIZE = 300;
    private final QrImageStorage storage;

    public ZxingCloudinaryQrImageProvider(QrImageStorage storage) {
        this.storage = storage;
    }

    @Override
    public String generateAndStore(UUID ticketId, String content) {
        if (ticketId == null || content == null || content.isBlank()) {
            throw new IllegalArgumentException("ticketId and QR content are required");
        }
        try {
            return storage.upload("prestigeplanner/qrcodes/" + ticketId, generatePng(content));
        } catch (IOException | WriterException e) {
            throw new IllegalStateException("Unable to generate or store static QR image", e);
        }
    }

    static byte[] generatePng(String content) throws WriterException, IOException {
        BitMatrix matrix =
                new QRCodeWriter()
                        .encode(
                                content,
                                BarcodeFormat.QR_CODE,
                                QR_SIZE,
                                QR_SIZE,
                                Map.of(EncodeHintType.CHARACTER_SET, "UTF-8"));
        BufferedImage image = MatrixToImageWriter.toBufferedImage(matrix);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("PNG writer is not available");
        }
        return output.toByteArray();
    }
}

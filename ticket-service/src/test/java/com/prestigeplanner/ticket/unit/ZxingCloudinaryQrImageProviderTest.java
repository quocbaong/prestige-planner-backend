package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.UUID;

import javax.imageio.ImageIO;

class ZxingCloudinaryQrImageProviderTest {
    @Test
    void generatesDecodablePngAndUsesDeterministicStorageKey() throws Exception {
        CapturingStorage storage = new CapturingStorage();
        ZxingCloudinaryQrImageProvider provider = new ZxingCloudinaryQrImageProvider(storage);
        UUID ticketId = UUID.randomUUID();
        String content = "ticket://event/event-1/ticket/TKT-ABCD1234";

        String url = provider.generateAndStore(ticketId, content);
        String decoded =
                new MultiFormatReader()
                        .decode(
                                new BinaryBitmap(
                                        new HybridBinarizer(
                                                new BufferedImageLuminanceSource(
                                                        ImageIO.read(
                                                                new ByteArrayInputStream(
                                                                        storage.bytes))))))
                        .getText();

        assertThat(url).isEqualTo("https://storage.test/prestigeplanner/qrcodes/" + ticketId + ".png");
        assertThat(storage.key).isEqualTo("prestigeplanner/qrcodes/" + ticketId);
        assertThat(decoded).isEqualTo(content);
        assertThat(storage.bytes).isNotEmpty();
    }

    private static final class CapturingStorage implements QrImageStorage {
        private String key;
        private byte[] bytes;

        @Override
        public String upload(String storageKey, byte[] pngBytes) {
            key = storageKey;
            bytes = pngBytes;
            return "https://storage.test/" + storageKey + ".png";
        }
    }
}

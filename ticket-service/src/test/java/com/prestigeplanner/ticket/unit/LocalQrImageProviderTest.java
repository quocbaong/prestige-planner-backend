package com.prestigeplanner.ticket.unit;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.prestigeplanner.ticket.qr.LocalQrImageProvider;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class LocalQrImageProviderTest {
    @Test
    void localPngDecodesToExactCheckinTokenWithoutNetwork() throws Exception {
        String token = "QR-" + UUID.randomUUID();
        String uri = new LocalQrImageProvider().generateAndStore(UUID.randomUUID(), token);
        assertThat(uri).startsWith("data:image/png;base64,");
        var png = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(uri.split(",", 2)[1])));
        var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(png)));
        assertThat(new MultiFormatReader().decode(bitmap).getText()).isEqualTo(token);
    }
}

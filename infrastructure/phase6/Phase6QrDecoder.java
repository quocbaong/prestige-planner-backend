import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;

import javax.imageio.ImageIO;
import java.io.File;

/** Small operator-side helper used by phase6-smoke-test.ps1. */
public final class Phase6QrDecoder {
    private Phase6QrDecoder() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: Phase6QrDecoder <png-file>");
        }
        var image = ImageIO.read(new File(args[0]));
        if (image == null) {
            throw new IllegalArgumentException("Image is not readable");
        }
        var result = new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(
                new BufferedImageLuminanceSource(image))));
        System.out.print(result.getText());
    }
}

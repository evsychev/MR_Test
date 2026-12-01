package org.example.render;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.QRCodeWriter;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

/** Square atlas cells contain opaque, integer-scaled QR symbols including their quiet zones. */
public final class QrAtlas {
    public static final int TILE = 256;
    public static final int COLUMNS = 3;
    public static final int ROWS = 2;
    private QrAtlas() {}

    public static void encode(List<String> payloads, ByteBuffer target) {
        int stride = TILE * COLUMNS;
        var writer = new QRCodeWriter();
        for (int i = 0; i < payloads.size(); i++) {
            try {
                var code = writer.encode(payloads.get(i), BarcodeFormat.QR_CODE, TILE, TILE,
                        Map.of(EncodeHintType.CHARACTER_SET, "UTF-8"));
                int start = (i / COLUMNS * TILE * stride + i % COLUMNS * TILE) * 4;
                for (int y = 0; y < TILE; y++) {
                    int offset = start + y * stride * 4;
                    for (int x = 0; x < TILE; x++) {
                        int rgb = code.get(x, y) ? 0 : 255;
                        target.put(offset++, (byte) rgb);
                        target.put(offset++, (byte) rgb);
                        target.put(offset++, (byte) rgb);
                        target.put(offset++, (byte) 255);
                    }
                }
            } catch (WriterException e) {
                throw new IllegalArgumentException("Unsupported QR banner payload", e);
            }
        }
    }
}

package org.example.render;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class QrAtlasTest {
    @Test void decodesOpaqueUprightSymbolsInBothAtlasRows() throws Exception {
        var labels = List.of("urn:uuid:20d406e3-b252-4fa4-a920-b0e68530697f", "https://example.org/",
                "Inspection", "Pump 4");
        int side = QrAtlas.TILE;
        int width = QrAtlas.COLUMNS * side;
        var pixels = ByteBuffer.allocate(width * QrAtlas.ROWS * side * 4);
        QrAtlas.encode(labels, pixels);
        for (int i = 0; i < labels.size(); i++) {
            byte[] luma = new byte[side * side];
            int start = i / QrAtlas.COLUMNS * side * width + i % QrAtlas.COLUMNS * side;
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    int offset = (start + y * width + x) * 4;
                    luma[y * side + x] = pixels.get(offset);
                    assertEquals((byte) 255, pixels.get(offset + 3));
                }
            }
            var image = new PlanarYUVLuminanceSource(luma, side, side, 0, 0, side, side, false);
            assertEquals(labels.get(i), new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText());
        }
    }
}

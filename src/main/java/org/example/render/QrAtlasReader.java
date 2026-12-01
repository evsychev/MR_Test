package org.example.render;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.nio.ByteBuffer;

/** Reads the visible QR pixels. Each result, including a failed scan, lasts until its tile changes. */
public final class QrAtlasReader {
    private final QRCodeReader decoder = new QRCodeReader();
    private final byte[] luminance = new byte[QrAtlas.TILE * QrAtlas.TILE];
    private final String[] results = new String[QrAtlas.COLUMNS * QrAtlas.ROWS];
    private final boolean[] scanned = new boolean[results.length];

    public void invalidate(int slot) {
        scanned[slot] = false;
        results[slot] = null;
    }

    /** Returns null when the visible part of the symbol cannot be decoded. */
    public String read(ByteBuffer atlas, int slot) {
        if (scanned[slot]) return results[slot];
        int side = QrAtlas.TILE;
        int stride = side * QrAtlas.COLUMNS;
        int firstPixel = slot / QrAtlas.COLUMNS * side * stride + slot % QrAtlas.COLUMNS * side;
        for (int y = 0; y < side; y++) {
            int offset = (firstPixel + y * stride) * 4;
            for (int x = 0; x < side; x++, offset += 4) {
                // QR pixels are grayscale. Composite masked (transparent) texels onto white.
                int gray = Byte.toUnsignedInt(atlas.get(offset));
                int alpha = Byte.toUnsignedInt(atlas.get(offset + 3));
                luminance[y * side + x] = (byte) (gray + 255 - alpha);
            }
        }
        var image = new PlanarYUVLuminanceSource(luminance, side, side, 0, 0, side, side, false);
        try {
            results[slot] = decoder.decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
        } catch (ReaderException unreadable) {
            results[slot] = null;
        }
        scanned[slot] = true;
        return results[slot];
    }
}

package org.example.render;

import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QrAtlasReaderTest {
    private final QrAtlasReader reader = new QrAtlasReader();
    private final int side = QrAtlas.TILE;
    private final int stride = side * QrAtlas.COLUMNS;
    private final ByteBuffer pixels = ByteBuffer.allocateDirect(stride * side * QrAtlas.ROWS * 4);

    @Test void readsReplacementImageInSecondRowWithNoAccessToItsMetadata() {
        var original = List.of("First", "Second", "Third", "Old banner");
        QrAtlas.encode(original, pixels);
        assertEquals("Old banner", reader.read(pixels, 3));

        // Replace only the fourth tile with an image supplied by a different producer.
        String replacement = "Pump \u2116 4 \u2014 \u041d\u0430\u0441\u043e\u0441";
        var source = ByteBuffer.allocate(stride * side * 4);
        QrAtlas.encode(List.of(replacement), source);
        for (int y = 0; y < side; y++) {
            pixels.put((side + y) * stride * 4, source, y * stride * 4, side * 4);
        }
        reader.invalidate(3);
        pixels.position(pixels.limit());
        assertEquals(replacement, reader.read(pixels, 3));
        assertEquals("First", reader.read(pixels, 0));
        assertEquals(pixels.limit(), pixels.position());
    }

    @Test void unreadableImageHasNoResultUntilReadablePixelsReturn() {
        String content = "Inspection route 24";
        QrAtlas.encode(List.of(content), pixels);
        assertEquals(content, reader.read(pixels, 0));
        // Leave a visible strip to aim at but obscure all finder patterns.
        for (int y = 0; y < side; y++) {
            for (int x = side / 8; x < side; x++) {
                pixels.putInt((y * stride + x) * 4, 0);
            }
        }
        reader.invalidate(0);
        assertNull(reader.read(pixels, 0));
        assertNull(reader.read(pixels, 0));
        QrAtlas.encode(List.of(content), pixels);
        reader.invalidate(0);
        assertEquals(content, reader.read(pixels, 0));
    }
}

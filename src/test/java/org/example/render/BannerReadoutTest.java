package org.example.render;

import java.nio.ByteBuffer;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BannerReadoutTest {
    @Test void longPayloadAppearsAboveUnchangedQrAndCanBeOccludedIndependently() {
        int side = QrAtlas.TILE;
        int stride = side * QrAtlas.COLUMNS;
        int base = BannerReadout.ATLAS_Y;
        var pixels = ByteBuffer.allocateDirect(stride * (base + BannerReadout.SIDE) * 4);
        String payload = "W".repeat(256);
        QrAtlas.encode(List.of("First", "Second", "Third", payload), pixels);
        var readout = new BannerReadout();
        var mask = new BannerOcclusion();
        readout.compose(pixels, 3, payload, mask);
        int lines = 0;
        boolean previousInk = false;
        for (int y = 0; y < side; y++) {
            boolean ink = false;
            for (int x = 0; x < BannerReadout.SIDE; x++) {
                ink |= Byte.toUnsignedInt(pixels.get(((base + y) * stride + x) * 4)) > 200;
            }
            if (ink && !previousInk) lines++;
            previousInk = ink;
            for (int x = 0; x < side; x++) {
                assertEquals(pixels.getInt(((side + y) * stride + x) * 4),
                        pixels.getInt(((base + side + y) * stride + side / 2 + x) * 4));
            }
        }
        assertTrue(lines > 1);
        assertEquals(0, pixels.getInt(((base + side - 1) * stride + side) * 4));
        mask.add(new float[]{-1,-1,.5f, 1,-1,.5f, 1,1,.5f, -1,1,.5f},
                new int[]{0,1,2,0,2,3}, new Matrix4f(), new Vector3f(0,0,1), 2, 1);
        assertTrue(mask.full());
        readout.compose(pixels, 3, payload, mask);
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < BannerReadout.SIDE; x++) {
                assertEquals(0, pixels.getInt(((base + y) * stride + x) * 4));
            }
        }
        assertFalse(mask.changed());
    }
}

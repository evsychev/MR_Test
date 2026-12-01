package org.example.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class BannerOcclusionTest {
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final float[] WALL = {-1,-1,0, 1,-1,0, 1,1,0, -1,1,0};
    private final BannerOcclusion mask = new BannerOcclusion();
    private final Vector3f eye = new Vector3f(0, 0, 2);

    private void wall(float z) {
        mask.add(WALL, TRIANGLES, new Matrix4f().translation(0, 0, z), eye, 1);
    }

    private ByteBuffer apply(int slot) {
        int bytes = QrAtlas.COLUMNS * QrAtlas.ROWS * QrAtlas.TILE * QrAtlas.TILE * 4;
        var pixels = ByteBuffer.allocate(bytes);
        Arrays.fill(pixels.array(), (byte)255);
        mask.apply(pixels, slot);
        return pixels;
    }

    private static int pixel(ByteBuffer rgba, int slot, int x, int y) {
        int row = slot / QrAtlas.COLUMNS * QrAtlas.TILE + y;
        int column = slot % QrAtlas.COLUMNS * QrAtlas.TILE + x;
        return rgba.getInt((row * QrAtlas.COLUMNS * QrAtlas.TILE + column) * 4);
    }

    @Test void wallBetweenViewerAndQrCoversBothTrianglesWithoutSeam() {
        wall(1);
        assertTrue(mask.full());
        assertTrue(mask.changed());
        var rgba = apply(4);
        for (int i = 0; i < QrAtlas.TILE; i++) assertEquals(0, pixel(rgba, 4, i, i));
        assertEquals(-1, pixel(rgba, 3, 10, 10));
        assertFalse(mask.changed());
        mask.clear();
        assertTrue(mask.changed());
    }

    @Test void wallBehindBannerBehindViewerOrFlushWithBannerDoesNotOcclude() {
        wall(-1);
        wall(3);
        wall(.001f);
        assertFalse(mask.changed());
    }

    @Test void movementPastWallEdgeAndTranslatedMeshAffectOnlyCoveredTexels() {
        var pose = new Matrix4f().translation(-1, 1, 1);
        mask.add(WALL, TRIANGLES, pose, eye, 1);
        var rgba = apply(0);
        assertEquals(0, pixel(rgba, 0, 30, 30));
        assertEquals(-1, pixel(rgba, 0, 30, 220));
        assertEquals(-1, pixel(rgba, 0, 220, 30));
        mask.clear();
        mask.add(WALL, TRIANGLES, pose, new Vector3f(-1, 1, 2), 1);
        assertTrue(mask.full());
    }

    @Test void doorwayRemainsOpenAndWallCrossingEyePlaneIsClipped() {
        mask.add(WALL, TRIANGLES, new Matrix4f().translation(-1.1f, 0, 1), eye, 1);
        mask.add(WALL, TRIANGLES, new Matrix4f().translation(1.1f, 0, 1), eye, 1);
        var rgba = apply(0);
        assertEquals(-1, pixel(rgba, 0, 128, 128));
        assertEquals(0, pixel(rgba, 0, 20, 128));
        assertEquals(0, pixel(rgba, 0, 236, 128));
        mask.clear();
        float[] sloping = {-1,-1,1, 1,-1,1, 0,1,2.1f};
        mask.add(sloping, new int[]{2,1,0}, new Matrix4f(), eye, 1);
        assertTrue(mask.full());
    }
}

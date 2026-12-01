package org.example.render;

import org.joml.Matrix4fc;
import org.joml.Vector3fc;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Projects scene triangles between an eye and the QR plane into a texture-space coverage mask. */
public final class BannerOcclusion {
    private static final int SIZE = QrAtlas.TILE;
    private static final float NEAR = .0001f;
    private final BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_BYTE_BINARY);
    private final byte[] bits = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
    private final byte[] uploaded = new byte[bits.length];
    private float[] projected = new float[0];
    private int[] codes = new int[0];
    // Clipping a triangle against six planes adds at most six vertices.
    private final float[] polygon = new float[30], clipped = new float[30];
    private final int[] pixelX = new int[10], pixelY = new int[10];

    public void clear() { Arrays.fill(bits, (byte) 0); }

    /** Mesh transform and eye position both use banner axes. +Y is the top of the QR. */
    public void add(float[] vertices, int[] indices, Matrix4fc bannerFromMesh, Vector3fc eye, float width) {
        add(vertices, indices, bannerFromMesh, eye, width, width);
    }

    public void add(float[] vertices, int[] indices, Matrix4fc bannerFromMesh, Vector3fc eye, float width, float height) {
        if (Math.abs(eye.z()) < .001f) return;
        // Allow a banner placed flush with a wall to remain visible (2 mm surface bias).
        float far = 1 - .002f / Math.abs(eye.z());
        if (far <= NEAR) return;
        if (projected.length < vertices.length) {
            projected = new float[vertices.length];
            codes = new int[vertices.length / 3];
        }
        int common = 63;
        for (int i = 0; i < vertices.length; i += 3) {
            float x = vertices[i], y = vertices[i + 1], z = vertices[i + 2];
            float bx = bannerFromMesh.m00()*x + bannerFromMesh.m10()*y + bannerFromMesh.m20()*z + bannerFromMesh.m30();
            float by = bannerFromMesh.m01()*x + bannerFromMesh.m11()*y + bannerFromMesh.m21()*z + bannerFromMesh.m31();
            float bz = bannerFromMesh.m02()*x + bannerFromMesh.m12()*y + bannerFromMesh.m22()*z + bannerFromMesh.m32();
            float ratio = bz / eye.z();
            float w = 1 - ratio;
            float u = .5f * w + (bx - eye.x() * ratio) / width;
            float v = .5f * w - (by - eye.y() * ratio) / height;
            projected[i] = u;
            projected[i + 1] = v;
            projected[i + 2] = w;
            int code = (w < NEAR ? 1 : 0) | (w > far ? 2 : 0) | (u < 0 ? 4 : 0)
                    | (u > w ? 8 : 0) | (v < 0 ? 16 : 0) | (v > w ? 32 : 0);
            codes[i / 3] = code;
            common &= code;
        }
        if (common != 0) return;
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            for (int i = 0; i + 2 < indices.length; i += 3) {
                int a = indices[i], b = indices[i + 1], c = indices[i + 2];
                if ((codes[a] & codes[b] & codes[c]) != 0) continue;
                System.arraycopy(projected, a * 3, polygon, 0, 3);
                System.arraycopy(projected, b * 3, polygon, 3, 3);
                System.arraycopy(projected, c * 3, polygon, 6, 3);
                int planes = codes[a] | codes[b] | codes[c];
                float[] src = polygon, dst = clipped;
                int count = 3;
                for (int plane = 1; plane <= 32 && count >= 3; plane <<= 1) {
                    if ((planes & plane) == 0) continue;
                    count = clip(src, dst, count, plane, far);
                    float[] swap = src;
                    src = dst;
                    dst = swap;
                }
                if (count < 3) continue;
                for (int k = 0; k < count; k++) {
                    float scale = SIZE / src[k * 3 + 2];
                    pixelX[k] = Math.round(src[k * 3] * scale);
                    pixelY[k] = Math.round(src[k * 3 + 1] * scale);
                }
                graphics.fillPolygon(pixelX, pixelY, count);
            }
        } finally {
            graphics.dispose();
        }
    }

    private static int clip(float[] src, float[] dst, int count, int plane, float far) {
        int length = 0;
        int previous = 3 * (count - 1);
        float start = distance(src, previous, plane, far);
        for (int end = 0; end < count * 3; end += 3) {
            float stop = distance(src, end, plane, far);
            if ((start < 0) != (stop < 0)) {
                float t = start / (start - stop);
                for (int axis = 0; axis < 3; axis++)
                    dst[length++] = src[previous + axis] + t * (src[end + axis] - src[previous + axis]);
            }
            if (stop >= 0) {
                System.arraycopy(src, end, dst, length, 3);
                length += 3;
            }
            previous = end;
            start = stop;
        }
        return length / 3;
    }

    private static float distance(float[] p, int i, int plane, float far) {
        float w = p[i + 2];
        return switch (plane) {
            case 1 -> w - NEAR;
            case 2 -> far - w;
            case 4 -> p[i];
            case 8 -> w - p[i];
            case 16 -> p[i + 1];
            default -> w - p[i + 1];
        };
    }

    public boolean full() {
        for (byte value : bits) if (value != -1) return false;
        return true;
    }

    public boolean covered(float u, float v) {
        return coveredTexel((int) (u * SIZE), (int) (v * SIZE));
    }

    boolean coveredTexel(int x, int y) {
        return (bits[(y * SIZE + x) / 8] & (128 >> (x % 8))) != 0;
    }

    void markUploaded() {
        System.arraycopy(bits, 0, uploaded, 0, bits.length);
    }

    public boolean changed() { return !Arrays.equals(bits, uploaded); }

    /** Clear all premultiplied RGBA channels in covered texels. */
    public void apply(ByteBuffer rgba, int slot) {
        int stride = SIZE * QrAtlas.COLUMNS;
        int origin = (slot / QrAtlas.COLUMNS * stride + slot % QrAtlas.COLUMNS) * SIZE;
        for (int i = 0; i < bits.length; i++) {
            int value = Byte.toUnsignedInt(bits[i]);
            if (value == 0) continue;
            int x = i * 8 % SIZE, y = i * 8 / SIZE;
            int index = (origin + y * stride + x) * 4;
            for (int j = 0; j < 8; j++) {
                if ((value & (128 >> j)) != 0) rgba.putInt(index + j * 4, 0);
            }
        }
        markUploaded();
    }
}

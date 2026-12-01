package org.example.vision;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;

/** Spatially distributed corners with rotation-normalized binary intensity descriptors. */
final class ImageFeatures {
    private static final int RADIUS = 17;
    private static final int[][] PAIRS = samplePairs();

    record Feature(int x, int y, String descriptor) {}

    static List<Feature> extract(BufferedImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        int[] gray = new int[Math.multiplyExact(w, h)];
        int[] line = new int[w];
        for (int y = 0; y < h; y++) {
            image.getRGB(0, y, w, 1, line, 0, w);
            for (int x = 0; x < w; x++) {
                int c = line[x];
                gray[y * w + x] = (77 * ((c >> 16) & 255) + 150 * ((c >> 8) & 255) + 29 * (c & 255)) >> 8;
            }
        }
        // Smooth the comparison samples before forming the binary descriptor.
        int[] smooth = new int[gray.length];
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int p = y * w + x;
                smooth[p] = (4 * gray[p] + 2 * (gray[p-1] + gray[p+1] + gray[p-w] + gray[p+w])
                        + gray[p-w-1] + gray[p-w+1] + gray[p+w-1] + gray[p+w+1]) >> 4;
            }
        }

        List<Feature> features = new ArrayList<>();
        int cell = Math.max(16, Math.max(w, h) / 30);
        for (int top = RADIUS; top < h - RADIUS; top += cell) {
            for (int left = RADIUS; left < w - RADIUS; left += cell) {
                double best = 120;
                int bx = -1;
                int by = -1;
                for (int y = top; y < Math.min(top + cell, h - RADIUS); y += 2) {
                    for (int x = left; x < Math.min(left + cell, w - RADIUS); x += 2) {
                        double score = cornerScore(smooth, w, x, y);
                        if (score > best) {
                            best = score;
                            bx = x;
                            by = y;
                        }
                    }
                }
                if (bx != -1) features.add(new Feature(bx, by, describe(smooth, w, bx, by)));
            }
        }
        return features;
    }

    // Smallest eigenvalue of the local gradient covariance matrix.
    private static double cornerScore(int[] gray, int w, int x, int y) {
        int xx = 0;
        int xy = 0;
        int yy = 0;
        for (int dy = -2; dy <= 2; dy += 2) {
            for (int dx = -2; dx <= 2; dx += 2) {
                int p = (y + dy) * w + x + dx;
                int gx = gray[p+1] - gray[p-1];
                int gy = gray[p+w] - gray[p-w];
                xx += gx * gx;
                xy += gx * gy;
                yy += gy * gy;
            }
        }
        return (xx + yy - Math.hypot(xx - yy, 2 * xy)) * 0.5;
    }

    private static String describe(int[] gray, int w, int x, int y) {
        int mx = 0;
        int my = 0;
        for (int dy = -8; dy <= 8; dy++) {
            for (int dx = -8; dx <= 8; dx++) {
                if (dy * dy + dx * dx > 64) continue;
                int value = gray[(y + dy) * w + x + dx];
                mx += dx * value;
                my += dy * value;
            }
        }
        double angle = Math.atan2(my, mx);
        double sin = Math.sin(angle);
        double cos = Math.cos(angle);
        byte[] descriptor = new byte[32];
        for (int bit = 0; bit < PAIRS.length; bit++) {
            int[] pair = PAIRS[bit];
            int a = rotatedIndex(x, y, pair[0], pair[1], cos, sin, w);
            int b = rotatedIndex(x, y, pair[2], pair[3], cos, sin, w);
            if (gray[a] < gray[b]) descriptor[bit / 8] |= (byte) (1 << (bit % 8));
        }
        return HexFormat.of().formatHex(descriptor);
    }

    private static int rotatedIndex(int x, int y, int dx, int dy, double cos, double sin, int w) {
        return (y + (int)Math.round(sin * dx + cos * dy)) * w + x + (int)Math.round(cos * dx - sin * dy);
    }

    private static int[][] samplePairs() {
        var random = new Random(610476L);
        var pairs = new int[256][4];
        for (int[] pair : pairs) {
            do {
                for (int i = 0; i < pair.length; i++) pair[i] = random.nextInt(23) - 11;
            } while (pair[0] == pair[2] && pair[1] == pair[3]);
        }
        return pairs;
    }
}

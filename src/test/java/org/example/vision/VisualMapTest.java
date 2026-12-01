package org.example.vision;

import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class VisualMapTest {
    @Test void relocalizesAnIndependentlyCapturedTranslatedRgbdFrame() {
        int width = 400;
        int height = 300;
        var mapFrame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var queryFrame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var random = new Random(314);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int gray = random.nextInt(256);
                mapFrame.setRGB(x, y, gray * 0x010101);
                if (x >= 16) queryFrame.setRGB(x - 16, y, gray * 0x010101);
            }
        }
        var intrinsics = new VisualMap.Intrinsics(400, 400, 200, 150);
        float[] depth = new float[width * height];
        Arrays.fill(depth, 4f);
        var map = VisualMap.capture(mapFrame, depth, intrinsics);
        var query = VisualMap.capture(queryFrame, depth, intrinsics);
        var alignment = VisualMap.align(map, query).orElseThrow();
        assertTrue(alignment.inliers() >= 20);
        var translation = alignment.targetFromSource().getTranslation(new Vector3d());
        assertEquals(.16, translation.x, 1e-5);
        assertEquals(0, translation.y, 1e-5);
        assertEquals(0, translation.z, 1e-5);
        assertTrue(alignment.rmsMeters() < 1e-4);
        Arrays.fill(depth, Float.NaN);
        assertTrue(VisualMap.capture(mapFrame, depth, intrinsics).isEmpty());
    }

    @Test void recoversRotatedTransformDespiteOutliersAndDepthNoise() {
        var random = new Random(5);
        Matrix4d reference = new Matrix4d().translation(4, 8, 1).rotateXYZ(.78, -.59, .43);
        var source = new ArrayList<VisualMap.Landmark>();
        var target = new ArrayList<VisualMap.Landmark>();
        for (int i = 0; i < 96; i++) {
            byte[] bits = new byte[32];
            random.nextBytes(bits);
            String descriptor = HexFormat.of().formatHex(bits);
            var v = new Vector3d(random.nextDouble() * 4, random.nextDouble() * 4, -random.nextDouble() * 4);
            source.add(new VisualMap.Landmark(v.x, v.y, v.z, descriptor));
            reference.transformPosition(v);
            v.add(random.nextGaussian() * .008, random.nextGaussian() * .008, random.nextGaussian() * .008);
            if (i % 3 == 0) v.add(random.nextDouble() + 1, -2, 3);
            target.add(new VisualMap.Landmark(v.x, v.y, v.z, descriptor));
        }
        var alignment = VisualMap.align(target, source).orElseThrow();
        assertEquals(64, alignment.inliers());
        assertTrue(alignment.rmsMeters() < .025);
        var mapped = VisualMap.transform(source, alignment.targetFromSource());
        assertTrue(mapped.get(1).position().distance(reference.transformPosition(source.get(1).position())) < .01);
    }

    @Test void duplicateDescriptorsAndDegenerateGeometryCannotLocalize() {
        var line = new ArrayList<VisualMap.Landmark>();
        var duplicates = new ArrayList<VisualMap.Landmark>();
        for (int i = 0; i < 50; i++) {
            String descriptor = "%064x".formatted(i);
            line.add(new VisualMap.Landmark(0, 0, i, descriptor));
            duplicates.add(new VisualMap.Landmark(i % 3, i % 2, i, "01".repeat(32)));
        }
        assertTrue(VisualMap.align(line, line).isEmpty());
        assertTrue(VisualMap.align(duplicates, duplicates).isEmpty());
    }
}

package org.example.banner;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.Random;
import javax.imageio.ImageIO;
import org.example.mapping.MapTool;
import org.example.mapping.MappedSite;
import org.joml.Matrix4d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MappedBannerTest {
    @TempDir Path directory;
    private final Quaternionf straight = new Quaternionf();

    private Path packet(Path parent, int shift) throws Exception {
        long now = System.currentTimeMillis();
        var stage = Files.createTempDirectory(parent, ".frame");
        var image = new BufferedImage(320, 240, BufferedImage.TYPE_BYTE_GRAY);
        var depth = new BufferedImage(320, 240, BufferedImage.TYPE_USHORT_GRAY);
        var texture = new Random(4983);
        for (int y = 0; y < 240; y++) {
            for (int x = 0; x < 368; x++) {
                int gray = texture.nextInt(256);
                if (x >= shift && x < shift + 320) {
                    image.getRaster().setSample(x-shift,y,0,gray);
                    depth.getRaster().setSample(x-shift,y,0,4000);
                }
            }
        }
        ImageIO.write(image, "PNG", stage.resolve("color.png").toFile());
        ImageIO.write(depth, "PNG", stage.resolve("depth.png").toFile());
        Files.writeString(stage.resolve("frame.json"),
                "{\"fx\":400,\"fy\":400,\"cx\":160,\"cy\":120,\"capturedAtMillis\":" + now + "}");
        return Files.move(stage, parent.resolve(Long.toString(now)), StandardCopyOption.ATOMIC_MOVE);
    }

    @Test void mergedAtlasRestoresLocalBannerAfterRestartWithDifferentTrackingOrigin() throws Exception {
        Path site = directory.resolve("site"), survey = directory.resolve("survey");
        Path data = Files.createDirectory(directory.resolve("packets"));
        var a = packet(data, 0);
        var b = packet(data, 16);
        var c = packet(data, 32);
        MapTool.main(new String[]{"init", site.toString(), "plant", "entry", a.toString()});
        MapTool.main(new String[]{"init", survey.toString(), "walk", "start", b.toString()});
        MapTool.main(new String[]{"extend", survey.toString(), "start", "end", c.toString()});
        MapTool.main(new String[]{"merge", site.toString(), "entry", survey.toString(), "start", "west-"});
        var map = new MappedSite(site);
        assertEquals(.32, map.atlas.siteFromTile("west-end").m30(), .001);
        MapTool.main(new String[]{"loop", site.toString(), "entry", "west-end"});
        Path database = directory.resolve("state.db");
        Path first = Files.createDirectory(directory.resolve("camera1"));
        var authorEye = new Vector3f(2, 1, 3);
        try (var author = new LocalBannerScene(map, new BannerStore(database, "user", "atlas:plant"), first, new Matrix4d())) {
            acquire(author, first, authorEye, 0);
            author.publish("inspection", new Vector3f(authorEye).add(.5f, 0, -1.5f), straight, .32f);
        }
        Path second = Files.createDirectory(directory.resolve("camera2"));
        var readerEye = new Vector3f(-3, 2, 1);
        try (var reader = new LocalBannerScene(map, new BannerStore(database, "user", "atlas:plant"), second, new Matrix4d())) {
            assertFalse(reader.localized());
            acquire(reader, second, readerEye, 32);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (reader.visible(readerEye, 1).isEmpty() && System.nanoTime() < deadline) Thread.sleep(30);
            var banner = reader.visible(readerEye, 1).getFirst();
            assertEquals("inspection", banner.payload());
            assertTrue(new Vector3f(readerEye).add(.5f - .32f, 0, -1.5f).equals(banner.position(), .005f));
            reader.resetTracking();
            assertTrue(reader.visible(readerEye, 1).isEmpty());
        }
    }

    private void acquire(LocalBannerScene scene, Path frames, Vector3f eye, int shift) throws Exception {
        Thread tracker = Thread.startVirtualThread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    scene.observeViewer(eye, straight);
                    Thread.sleep(16);
                }
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        });
        try {
            Thread.sleep(200);
            long deadline = System.nanoTime() + 8_000_000_000L;
            while (!scene.localized() && System.nanoTime() < deadline) {
                packet(frames, shift);
                Thread.sleep(350);
            }
            assertTrue(scene.localized(), "Two live exposures must agree on a site pose");
        } finally {
            tracker.interrupt();
            tracker.join();
        }
    }
}

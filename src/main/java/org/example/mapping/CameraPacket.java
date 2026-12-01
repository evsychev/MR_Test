package org.example.mapping;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.DataBuffer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.example.vision.VisualMap;

/** A rectified, co-registered RGB-D exposure; depth samples are millimeters. */
public record CameraPacket(long capturedAtMillis, List<VisualMap.Landmark> landmarks) {
    private record Metadata(double fx, double fy, double cx, double cy, long capturedAtMillis) {}
    private static final ObjectMapper JSON = new ObjectMapper();

    public static CameraPacket read(Path directory) throws IOException {
        var info = JSON.readValue(directory.resolve("frame.json").toFile(), Metadata.class);
        var image = ImageIO.read(directory.resolve("color.png").toFile());
        var depth = ImageIO.read(directory.resolve("depth.png").toFile());
        if (image == null || depth == null || image.getWidth() != depth.getWidth()
                || image.getHeight() != depth.getHeight() || depth.getRaster().getNumBands() != 1
                || depth.getRaster().getTransferType() != DataBuffer.TYPE_USHORT || info.capturedAtMillis <= 0) {
            throw new IOException("Expected a timestamped image and registered 16-bit depth PNG of the same size");
        }
        var raster = depth.getRaster();
        int width = image.getWidth();
        float[] meters = new float[Math.multiplyExact(width, image.getHeight())];
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < width; x++) meters[y * width + x] = raster.getSample(x, y, 0) * .001f;
        }
        return new CameraPacket(info.capturedAtMillis, VisualMap.capture(image, meters,
                new VisualMap.Intrinsics(info.fx, info.fy, info.cx, info.cy)));
    }
}

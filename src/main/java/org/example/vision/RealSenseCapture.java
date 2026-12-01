package org.example.vision;

import com.fasterxml.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferUShort;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.UUID;

import static java.lang.foreign.ValueLayout.*;

/** Capture rectified infrared and registered depth from a stereo RealSense device. */
public final class RealSenseCapture {
    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static final int DEPTH = 1, INFRARED = 3, Z16 = 1, Y8 = 9;
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException("RealSenseCapture <library-path> <output-directory> [count: 0=live] [interval-ms]");
        }
        int count = args.length > 2 ? Integer.parseInt(args[2]) : 1;
        long interval = args.length > 3 ? Long.parseLong(args[3]) : 250;
        if (count < 0 || interval < 0) throw new IllegalArgumentException("Capture count and interval must be nonnegative");
        Path output = Files.createDirectories(Path.of(args[1]));
        try (var library = Arena.ofConfined()) {
            var rs = new RealSenseLibrary(Path.of(args[0]), library);
            int version = (int) rs.checked("rs2_get_api_version", JAVA_INT);
            try (var contextScope = Arena.ofConfined()) {
                var ctx = rs.resource(contextScope, "rs2_delete_context", "rs2_create_context", version);
                try (var pipelineScope = Arena.ofConfined(); var configScope = Arena.ofConfined()) {
                    var pipeline = rs.resource(pipelineScope, "rs2_delete_pipeline", "rs2_create_pipeline", ctx);
                    var config = rs.resource(configScope, "rs2_delete_config", "rs2_create_config");
                    rs.checked("rs2_config_enable_stream", null, config, INFRARED, 1, WIDTH, HEIGHT, Y8, 30);
                    rs.checked("rs2_config_enable_stream", null, config, DEPTH, 0, WIDTH, HEIGHT, Z16, 30);
                    try (var profile = Arena.ofConfined()) {
                        rs.resource(profile, "rs2_delete_pipeline_profile", "rs2_pipeline_start_with_config", pipeline, config);
                        try {
                            capture(rs, pipeline, output, count, interval);
                        } finally {
                            rs.checked("rs2_pipeline_stop", null, pipeline);
                        }
                    }
                }
            }
        }
    }

    private static void capture(RealSenseLibrary rs, MemorySegment pipeline, Path output, int count, long interval)
            throws IOException, InterruptedException {
        var livePackets = new ArrayDeque<Path>();
        // Allow the stereo imager to settle and the global clock estimator to collect samples.
        for (int i = 0; i < 30; i++) {
            try (var frames = Arena.ofConfined()) {
                rs.resource(frames, "rs2_release_frame", "rs2_pipeline_wait_for_frames", pipeline, 5000);
            }
        }
        for (int n = 0; count == 0 || n < count; n++) {
            try (var frames = Arena.ofConfined()) {
                var set = rs.resource(frames, "rs2_release_frame", "rs2_pipeline_wait_for_frames", pipeline, 5000);
                Path packet = writeFrames(rs, frames, set, output);
                System.out.println(packet);
                if (count == 0) {
                    livePackets.addLast(packet);
                    if (livePackets.size() > 16) discard(livePackets.removeFirst());
                }
            }
            if (count == 0 || n + 1 < count) Thread.sleep(interval);
        }
    }

    private record Frame(MemorySegment handle, MemorySegment profile, int format, int index, int stream) {}

    private static Path writeFrames(RealSenseLibrary rs, Arena frames, MemorySegment set, Path output) throws IOException {
        Frame ir = null;
        Frame depth = null;
        int count = (int) rs.checked("rs2_embedded_frames_count", JAVA_INT, set);
        for (int n = 0; n < count; n++) {
            var handle = rs.resource(frames, "rs2_release_frame", "rs2_extract_frame", set, n);
            var profile = (MemorySegment) rs.checked("rs2_get_frame_stream_profile", ADDRESS, handle);
            var data = frames.allocate(JAVA_INT, 5);
            rs.checked("rs2_get_stream_profile_data", null, profile, data, data.asSlice(4), data.asSlice(8),
                    data.asSlice(12), data.asSlice(16));
            var frame = new Frame(handle, profile, data.get(JAVA_INT, 4), data.get(JAVA_INT, 8), data.get(JAVA_INT, 0));
            if (frame.stream == INFRARED && frame.format == Y8 && frame.index == 1) ir = frame;
            if (frame.stream == DEPTH && frame.format == Z16) depth = frame;
        }
        if (ir == null || depth == null) throw new IOException("Synchronized infrared and depth frames required");
        var intrinsics = intrinsics(rs, frames, ir);
        var depthIntrinsics = intrinsics(rs, frames, depth);
        if (!intrinsics.equals(depthIntrinsics)) throw new IOException("Depth pixels are not registered to infrared");
        var extrinsics = frames.allocate(JAVA_FLOAT, 12);
        rs.checked("rs2_get_extrinsics", null, depth.profile, ir.profile, extrinsics);
        for (int i = 0; i < 12; i++) {
            double ideal = i == 0 || i == 4 || i == 8 ? 1 : 0;
            if (!(Math.abs(extrinsics.getAtIndex(JAVA_FLOAT, i) - ideal) < 1e-4)) {
                throw new IOException("Depth and infrared optical frames differ");
            }
        }
        long timestamp = timestamp(rs, ir);
        if (Math.abs(timestamp - timestamp(rs, depth)) > 10) throw new IOException("Unsynchronized depth");
        var gray = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_GRAY);
        var z = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_USHORT_GRAY);
        var pixels = ((DataBufferByte)gray.getRaster().getDataBuffer()).getData();
        var millimeters = ((DataBufferUShort)z.getRaster().getDataBuffer()).getData();
        int irStride = stride(rs, ir, WIDTH);
        int zStride = stride(rs, depth, WIDTH * 2);
        var irData = buffer(rs, ir, irStride);
        var zData = buffer(rs, depth, zStride);
        float scale = (float) rs.checked("rs2_depth_frame_get_units", JAVA_FLOAT, depth.handle);
        if (!Float.isFinite(scale) || scale <= 0) throw new IOException("Invalid depth scale");
        for (int y = 0; y < HEIGHT; y++) {
            MemorySegment.copy(irData, JAVA_BYTE, (long)y * irStride, pixels, y * WIDTH, WIDTH);
            for (int x = 0; x < WIDTH; x++) {
                int raw = Short.toUnsignedInt(zData.get(JAVA_SHORT_UNALIGNED, (long)y * zStride + 2L * x));
                int mm = Math.round(raw * scale * 1000);
                millimeters[y * WIDTH + x] = mm <= 65535 ? (short)mm : 0;
            }
        }
        return publish(output, timestamp, gray, z, intrinsics);
    }

    private static int stride(RealSenseLibrary rs, Frame frame, int minimum) throws IOException {
        int stride = (int) rs.checked("rs2_get_frame_stride_in_bytes", JAVA_INT, frame.handle);
        if (stride < minimum) throw new IOException("Invalid frame stride");
        return stride;
    }

    private static MemorySegment buffer(RealSenseLibrary rs, Frame frame, int stride) throws IOException {
        int bytes = (int) rs.checked("rs2_get_frame_data_size", JAVA_INT, frame.handle);
        if (bytes < (long)stride * HEIGHT) throw new IOException("Truncated frame buffer");
        return ((MemorySegment)rs.checked("rs2_get_frame_data", ADDRESS, frame.handle)).reinterpret(bytes);
    }

    private static VisualMap.Intrinsics intrinsics(RealSenseLibrary rs, Arena frames, Frame frame) throws IOException {
        // rs2_intrinsics: width, height, ppx, ppy, fx, fy, distortion model, five coefficients.
        var data = frames.allocate(48, 4);
        rs.checked("rs2_get_video_stream_intrinsics", null, frame.profile, data);
        if (data.get(JAVA_INT, 0) != WIDTH || data.get(JAVA_INT, 4) != HEIGHT) throw new IOException("Unexpected resolution");
        int distortion = data.get(JAVA_INT, 24);
        if (distortion != 0) {
            if (distortion != 1 && distortion != 2 && distortion != 4) throw new IOException("Unsupported lens model");
            for (int i = 28; i < 48; i += 4) {
                if (data.get(JAVA_FLOAT, i) != 0) throw new IOException("Rectified pinhole stream required");
            }
        }
        return new VisualMap.Intrinsics(data.get(JAVA_FLOAT, 16), data.get(JAVA_FLOAT, 20),
                data.get(JAVA_FLOAT, 8), data.get(JAVA_FLOAT, 12));
    }

    private static long timestamp(RealSenseLibrary rs, Frame frame) throws IOException {
        int clock = (int) rs.checked("rs2_get_frame_timestamp_domain", JAVA_INT, frame.handle);
        if (clock != 1 && clock != 2) throw new IOException("Enable RealSense global time for the stereo sensor");
        double time = (double) rs.checked("rs2_get_frame_timestamp", JAVA_DOUBLE, frame.handle);
        if (!(Math.abs(time - System.currentTimeMillis()) < 1500)) throw new IOException("Frame clock is stale or unsynchronized");
        return Math.round(time);
    }

    static Path publish(Path output, long timestamp, BufferedImage gray, BufferedImage depth,
                        VisualMap.Intrinsics intrinsics) throws IOException {
        Path target = output.resolve(timestamp + "-" + UUID.randomUUID());
        Path staging = Files.createTempDirectory(output, ".capture-");
        try {
            ImageIO.write(gray, "PNG", staging.resolve("color.png").toFile());
            ImageIO.write(depth, "PNG", staging.resolve("depth.png").toFile());
            JSON.writeValue(staging.resolve("frame.json").toFile(), Map.of("fx", intrinsics.fx(), "fy", intrinsics.fy(),
                    "cx", intrinsics.cx(), "cy", intrinsics.cy(), "capturedAtMillis", timestamp));
            return Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            if (Files.exists(staging)) discard(staging);
        }
    }

    private static void discard(Path packet) throws IOException {
        Files.deleteIfExists(packet.resolve("frame.json"));
        Files.deleteIfExists(packet.resolve("color.png"));
        Files.deleteIfExists(packet.resolve("depth.png"));
        Files.deleteIfExists(packet);
    }
}

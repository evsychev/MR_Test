package org.example.mapping;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.List;
import org.example.atlas.SiteAtlas;
import org.example.vision.VisualMap;
import org.example.vision.VisualMap.Landmark;

/** Offline authoring. Raw camera packets stay on the scanning workstation. */
public final class MapTool {
    private static final ObjectMapper JSON = new ObjectMapper();
    private MapTool() {}

    public static void main(String[] args) throws IOException {
        int expected = args.length == 0 ? -1 : switch (args[0]) {
            case "init", "extend", "survey" -> 5;
            case "loop" -> 4;
            case "merge" -> 6;
            default -> -1;
        };
        if (args.length != expected) throw new IllegalArgumentException(
                "init DIR SITE TILE PACKET | extend DIR NEIGHBOR TILE PACKET | loop DIR TILE_A TILE_B"
                + " | merge DIR DEST_TILE SURVEY_DIR SURVEY_TILE PREFIX | survey DIR SITE PREFIX PACKETS_DIR");
        Path directory = Path.of(args[1]);
        Files.createDirectories(directory.resolve("tiles"));
        try (var channel = FileChannel.open(directory.resolve(".capture.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); var lock = channel.lock()) {
            switch (args[0]) {
                case "init", "extend" -> {
                    var points = CameraPacket.read(Path.of(args[4])).landmarks();
                    if (points.size() < 16) throw new IOException("Too few distinct depth features in this exposure");
                    String tile = args[3];
                    if (args[0].equals("init")) {
                        if (Files.exists(directory.resolve("atlas.json"))) throw new IOException("Atlas already exists");
                        writeTile(directory, tile, points);
                        SiteAtlas.initialize(directory, args[2], tile);
                    } else {
                        var atlas = SiteAtlas.load(directory);
                        if (atlas.tiles().contains(tile)) throw new IOException("Tile already exists");
                        var result = match(MappedSite.read(directory, args[2]), points);
                        writeTile(directory, tile, points);
                        atlas.addTile(tile, args[2], result.targetFromSource());
                    }
                }
                case "survey" -> survey(directory, args[2], args[3], Path.of(args[4]));
                case "merge" -> merge(directory, args[2], Path.of(args[3]), args[4], args[5]);
                case "loop" -> {
                    var atlas = SiteAtlas.load(directory);
                    var overlap = match(MappedSite.read(directory, args[2]), MappedSite.read(directory, args[3]));
                    atlas.addOverlap(args[2], args[3], overlap.targetFromSource());
                }
                default -> throw new IllegalArgumentException("Unknown mapping command");
            }
        }
    }

    /** Import an ordered walk. Resume using the same immutable sequence and prefix after interruption. */
    private static void survey(Path dir, String siteId, String prefix, Path packets) throws IOException {
        List<Path> sequence;
        try (var entries = Files.list(packets)) {
            sequence = entries.filter(p -> !p.getFileName().toString().startsWith(".")
                    && Files.isRegularFile(p.resolve("frame.json"))).sorted().toList();
        }
        if (sequence.isEmpty()) throw new IOException("No RGB-D packets in " + packets);
        SiteAtlas atlas = Files.exists(dir.resolve("atlas.json")) ? SiteAtlas.load(dir) : null;
        if (atlas != null && !siteId.equals(atlas.siteId())) throw new IOException("Destination site differs");
        String previous = null;
        List<Landmark> lastPoints = List.of();
        var existing = atlas == null ? java.util.Set.<String>of() : atlas.tiles();
        for (Path packet : sequence) {
            String tile = prefix + packet.getFileName();
            if (existing.contains(tile)) {
                previous = tile;
                lastPoints = List.of();
                continue;
            }
            var points = CameraPacket.read(packet).landmarks();
            if (points.size() < 16) throw new IOException("Insufficient depth landmarks: " + packet);
            if (atlas == null) {
                writeTile(dir, tile, points);
                atlas = SiteAtlas.initialize(dir, siteId, tile);
            } else {
                if (previous == null) throw new IOException("Survey must overlap the existing sequence; use merge for independent walks");
                if (lastPoints.isEmpty()) lastPoints = MappedSite.read(dir, previous);
                var registration = VisualMap.align(lastPoints, points);
                if (registration.isEmpty()) throw new IOException("Gap between " + previous + " and " + packet);
                writeTile(dir, tile, points);
                atlas.addTile(tile, previous, registration.get().targetFromSource());
            }
            previous = tile;
            lastPoints = points;
        }
    }

    private static void merge(Path dir, String destTile, Path surveyDir, String surveyTile,
                              String prefix) throws IOException {
        if (Files.isSameFile(dir, surveyDir)) throw new IOException("Expected an independent survey");
        var dest = SiteAtlas.load(dir);
        var survey = SiteAtlas.load(surveyDir);
        var existing = dest.tiles();
        dest.siteFromTile(destTile);
        survey.siteFromTile(surveyTile);
        var overlap = match(MappedSite.read(dir, destTile), MappedSite.read(surveyDir, surveyTile));
        for (String id : survey.tiles()) {
            if (existing.contains(prefix + id)) throw new IOException("Imported name already exists: " + prefix + id);
        }
        for (String id : survey.tiles()) writeTile(dir, prefix + id, MappedSite.read(surveyDir, id));
        dest.merge(survey, destTile, surveyTile, prefix, overlap.targetFromSource());
    }

    private static VisualMap.Alignment match(List<Landmark> target, List<Landmark> source) throws IOException {
        return VisualMap.align(target, source).orElseThrow(() -> new IOException(
                "No geometrically verified overlap. Capture an intermediate view with more shared features."));
    }

    private static void writeTile(Path dir, String tile, List<Landmark> points) throws IOException {
        // The atlas manifest is the commit point. Orphan files from interrupted imports are safe to replace.
        JSON.writeValue(MappedSite.file(dir, tile, ".json").toFile(), points);
        JSON.writeValue(MappedSite.file(dir, tile, ".words").toFile(), MappedSite.words(points));
    }
}

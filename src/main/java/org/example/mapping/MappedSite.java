package org.example.mapping;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.atlas.SiteAtlas;
import org.example.vision.VisualMap;
import org.example.vision.VisualMap.Landmark;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Disk-backed metric keyframes with a compact visual-word index for cold starts. */
public final class MappedSite {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<Landmark>> POINTS = new TypeReference<>() {};
    private final Path directory;
    public final SiteAtlas atlas;
    private final Map<Integer, List<String>> postings = new HashMap<>();
    private final LinkedHashMap<String, List<Landmark>> cache = new LinkedHashMap<>(16, .75f, true);
    public record Fix(String tile, Matrix4d siteFromCamera, int inliers) {}

    public MappedSite(Path directory) throws IOException {
        this.directory = directory;
        atlas = SiteAtlas.load(directory);
        for (String tile : atlas.tiles()) {
            for (int word : JSON.readValue(file(directory, tile, ".words").toFile(), int[].class)) {
                postings.computeIfAbsent(word, ignored -> new ArrayList<>()).add(tile);
            }
        }
    }

    static Path file(Path dir, String id, String suffix) {
        if (!id.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")) throw new IllegalArgumentException("Invalid tile ID");
        return dir.resolve("tiles").resolve(id + suffix);
    }

    static List<Landmark> read(Path dir, String id) throws IOException {
        return List.copyOf(JSON.readValue(file(dir, id, ".json").toFile(), POINTS));
    }

    static int[] words(List<Landmark> points) {
        // Four independent descriptor fragments vote for a tile; repeated textures vote once per fragment.
        return points.stream().flatMapToInt(point -> java.util.stream.IntStream.range(0, 4)
                .map(i -> (i << 16) | Integer.parseInt(point.descriptor(), i * 16, i * 16 + 4, 16)))
                .distinct().sorted().toArray();
    }

    public Optional<Fix> locate(List<Landmark> frame, String previousTile) throws IOException {
        Map<String, Double> scores = new HashMap<>();
        for (int word : words(frame)) {
            var matches = postings.get(word);
            if (matches != null) {
                double weight = 1.0 / matches.size();
                for (String id : matches) scores.merge(id, weight, Double::sum);
            }
        }
        var candidates = new LinkedHashSet<String>();
        scores.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                .thenComparing(Map.Entry::getKey)).limit(12).forEach(entry -> candidates.add(entry.getKey()));
        if (previousTile != null) {
            candidates.add(previousTile);
            candidates.addAll(atlas.neighbors(previousTile));
        }
        List<Fix> fixes = new ArrayList<>();
        for (String tile : candidates) {
            var points = cache.get(tile);
            if (points == null) {
                points = read(directory, tile);
                if (cache.size() == 24) cache.pollFirstEntry();
                cache.put(tile, points);
            }
            VisualMap.align(points, frame).ifPresent(hit -> fixes.add(new Fix(tile,
                    atlas.siteFromTile(tile).mul(hit.targetFromSource()), hit.inliers())));
        }
        fixes.sort(Comparator.comparingInt(Fix::inliers).reversed());
        if (fixes.isEmpty()) return Optional.empty();
        var best = fixes.getFirst();
        for (var other : fixes.subList(1, fixes.size())) {
            if (other.inliers < best.inliers * .75) break;
            if (!close(best.siteFromCamera, other.siteFromCamera, .30, 8)) return Optional.empty();
        }
        return Optional.of(best);
    }

    public static boolean close(Matrix4dc first, Matrix4dc second, double meters, double degrees) {
        Matrix4d delta = new Matrix4d(first).invert().mul(second);
        return delta.m30()*delta.m30() + delta.m31()*delta.m31() + delta.m32()*delta.m32() <= meters*meters
                && (delta.m00() + delta.m11() + delta.m22() - 1) * .5 >= Math.cos(Math.toRadians(degrees));
    }
}

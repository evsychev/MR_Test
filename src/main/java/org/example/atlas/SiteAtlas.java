package org.example.atlas;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Quaterniond;
import org.joml.Vector3dc;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Lightweight metric placement index. Feature clouds are loaded separately, one tile at a time. */
public final class SiteAtlas {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}");
    private static final double MAX_LOOP_ERROR_METERS = 0.20;
    private static final double MAX_LOOP_ANGLE = Math.toRadians(3);

    private final Path directory;
    private volatile Manifest current;

    private SiteAtlas(Path directory, Manifest manifest) {
        this.directory = directory;
        this.current = manifest;
    }

    public static SiteAtlas load(Path directory) throws IOException {
        Path path = directory.toAbsolutePath().normalize();
        return new SiteAtlas(path, read(path));
    }

    public static SiteAtlas initialize(Path directory, String siteId, String firstTile) throws IOException {
        requireId(siteId);
        requireId(firstTile);
        Path path = directory.toAbsolutePath().normalize();
        Files.createDirectories(path);
        Manifest manifest = new Manifest(1, siteId, firstTile, Map.of(firstTile, Pose.from(new Matrix4d())), List.of());
        withWriter(path, () -> {
            if (Files.exists(path.resolve("atlas.json"))) {
                throw new IOException("This site already has an atlas");
            }
            write(path, manifest);
        });
        return new SiteAtlas(path, manifest);
    }

    public String siteId() {
        return current.siteId();
    }

    public Set<String> tiles() {
        return Set.copyOf(current.placements().keySet());
    }

    /** Transforms tile-local coordinates in meters into site coordinates. */
    public Matrix4d siteFromTile(String tileId) {
        return lookup(current, tileId).matrix();
    }

    public List<String> neighbors(String tileId) {
        Manifest manifest = current;
        lookup(manifest, tileId);
        return manifest.edges().stream().filter(edge -> edge.contains(tileId))
                .map(edge -> edge.other(tileId)).sorted().toList();
    }

    /** Candidate tiles ranked by distance to their mapping origin. */
    public List<String> nearby(Vector3dc position, double radiusMeters, int limit) {
        if (!position.isFinite() || !Double.isFinite(radiusMeters) || radiusMeters < 0 || limit < 0) {
            throw new IllegalArgumentException("Invalid atlas search");
        }
        Map<String, Pose> poses = current.placements();
        return poses.keySet().stream()
                .filter(id -> poses.get(id).distanceSquared(position) <= radiusMeters * radiusMeters)
                .sorted(Comparator.<String>comparingDouble(id -> poses.get(id).distanceSquared(position))
                        .thenComparing(Comparator.naturalOrder()))
                .limit(limit).toList();
    }

    /** Register a mapped tile after geometric verification of corresponding landmarks. */
    public void addTile(String tileId, String neighborId, Matrix4dc neighborFromTile) throws IOException {
        requireId(tileId);
        Pose relative = Pose.from(neighborFromTile);
        update(manifest -> {
            if (manifest.placements().containsKey(tileId)) throw new IllegalArgumentException("Tile already exists: " + tileId);
            Matrix4d siteFromNeighbor = lookup(manifest, neighborId).matrix();
            manifest.placements().put(tileId, Pose.from(siteFromNeighbor.mul(relative.matrix())));
            manifest.edges().add(new Edge(neighborId, tileId));
        });
    }

    /** Append a separately surveyed graph in a single manifest commit. Existing tile poses stay stable. */
    public void merge(SiteAtlas survey, String destinationTile, String surveyTile,
                      String prefix, Matrix4dc destinationTileFromSurveyTile) throws IOException {
        Manifest imported = survey.current;
        Pose overlap = Pose.from(destinationTileFromSurveyTile);
        update(manifest -> {
            Matrix4d siteFromSurvey = lookup(manifest, destinationTile).matrix().mul(overlap.matrix())
                    .mul(lookup(imported, surveyTile).matrix().invert());
            imported.placements().forEach((id, pose) -> {
                String name = prefix + id;
                requireId(name);
                if (manifest.placements().putIfAbsent(name, Pose.from(new Matrix4d(siteFromSurvey)
                        .mul(pose.matrix()))) != null) throw new IllegalArgumentException("Tile already exists: " + name);
            });
            for (Edge edge : imported.edges()) manifest.edges().add(new Edge(prefix + edge.a, prefix + edge.b));
            manifest.edges().add(new Edge(destinationTile, prefix + surveyTile));
        });
    }

    /** Reject conflicting loop closures rather than silently displacing published content. */
    public void addOverlap(String tileA, String tileB, Matrix4dc aFromB) throws IOException {
        Pose measured = Pose.from(aFromB);
        update(manifest -> {
            if (tileA.equals(tileB)) throw new IllegalArgumentException("Expected two distinct tiles");
            Matrix4d predicted = lookup(manifest, tileA).matrix().invert().mul(lookup(manifest, tileB).matrix());
            Matrix4d error = predicted.invert().mul(measured.matrix());
            double displacement = Math.sqrt(error.m30() * error.m30() + error.m31() * error.m31() + error.m32() * error.m32());
            double cosine = Math.clamp((error.m00() + error.m11() + error.m22() - 1) / 2, -1, 1);
            if (displacement > MAX_LOOP_ERROR_METERS || Math.acos(cosine) > MAX_LOOP_ANGLE) {
                throw new IllegalArgumentException("Overlap is inconsistent with existing tile placements");
            }
            if (manifest.edges().stream().noneMatch(edge -> edge.contains(tileA) && edge.contains(tileB))) {
                manifest.edges().add(new Edge(tileA, tileB));
            }
        });
    }

    private void update(Consumer<Manifest> change) throws IOException {
        withWriter(directory, () -> {
            Manifest next = read(directory);
            if (!next.siteId().equals(siteId())) throw new IOException("Atlas identity changed");
            change.accept(next);
            write(directory, next);
            current = next;
        });
    }

    // File locks coordinate processes. The monitor also serializes overlapping JVM file locks.
    private static synchronized void withWriter(Path directory, IOAction action) throws IOException {
        try (FileChannel channel = FileChannel.open(directory.resolve(".atlas.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock()) {
            action.run();
        }
    }

    @FunctionalInterface
    private interface IOAction {
        void run() throws IOException;
    }

    private static void write(Path directory, Manifest manifest) throws IOException {
        Path temporary = Files.createTempFile(directory, "atlas-", ".tmp");
        try {
            JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), manifest);
            Files.move(temporary, directory.resolve("atlas.json"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Manifest read(Path directory) throws IOException {
        Manifest source = JSON.readValue(directory.resolve("atlas.json").toFile(), Manifest.class);
        try {
            if (source.version() != 1) throw new IllegalArgumentException("Unsupported atlas version");
            requireId(source.siteId());
            lookup(source, source.origin());
            var adjacency = new LinkedHashMap<String, Set<String>>();
            source.placements().forEach((id, pose) -> {
                requireId(id);
                pose.validate();
                adjacency.put(id, new HashSet<>());
            });
            for (var edge : source.edges()) {
                if (edge.a().equals(edge.b()) || !adjacency.get(edge.a()).add(edge.b())) {
                    throw new IllegalArgumentException("Invalid atlas edge");
                }
                adjacency.get(edge.b()).add(edge.a());
            }
            var visit = new ArrayDeque<String>();
            var reached = new HashSet<String>();
            visit.add(source.origin());
            while (!visit.isEmpty()) {
                String id = visit.remove();
                if (reached.add(id)) visit.addAll(adjacency.get(id));
            }
            if (reached.size() != adjacency.size()) throw new IllegalArgumentException("Disconnected atlas");
            return new Manifest(source.version(), source.siteId(), source.origin(),
                    new LinkedHashMap<>(source.placements()), new ArrayList<>(source.edges()));
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new IOException("Invalid atlas manifest", failure);
        }
    }

    private static Pose lookup(Manifest manifest, String tileId) {
        Pose pose = manifest.placements().get(tileId);
        if (pose == null) throw new IllegalArgumentException("Unknown tile: " + tileId);
        return pose;
    }

    private static void requireId(String id) {
        if (id == null || !IDENTIFIER.matcher(id).matches()) throw new IllegalArgumentException("Invalid atlas identifier: " + id);
    }

    private record Manifest(int version, String siteId, String origin, Map<String, Pose> placements, List<Edge> edges) {}

    private record Edge(String a, String b) {
        boolean contains(String id) { return a.equals(id) || b.equals(id); }
        String other(String id) { return a.equals(id) ? b : a; }
    }

    private record Pose(double x, double y, double z, double qx, double qy, double qz, double qw) {
        static Pose from(Matrix4dc transform) {
            Quaterniond rotation = transform.getNormalizedRotation(new Quaterniond()).normalize();
            Pose pose = new Pose(transform.m30(), transform.m31(), transform.m32(),
                    rotation.x, rotation.y, rotation.z, rotation.w);
            pose.validate();
            if (!transform.isFinite() || !pose.matrix().equals(transform, 1e-6)) {
                throw new IllegalArgumentException("Expected a rigid metric transform");
            }
            return pose;
        }

        void validate() {
            double lengthSquared = qx * qx + qy * qy + qz * qz + qw * qw;
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Double.isFinite(lengthSquared) || Math.abs(lengthSquared - 1) > 1e-6) {
                throw new IllegalArgumentException("Invalid metric pose");
            }
        }

        Matrix4d matrix() {
            return new Matrix4d().translationRotate(x, y, z, qx, qy, qz, qw);
        }

        double distanceSquared(Vector3dc position) {
            return position.distanceSquared(x, y, z);
        }
    }
}

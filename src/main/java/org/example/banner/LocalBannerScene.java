package org.example.banner;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.sql.SQLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.example.mapping.CameraPacket;
import org.example.mapping.HeadHistory;
import org.example.mapping.MappedSite;
import org.joml.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Connects timestamped camera observations, the site atlas and locally saved banner poses. */
public final class LocalBannerScene implements BannerScene, BannerLibrary {
    private static final Logger LOG = LoggerFactory.getLogger(LocalBannerScene.class);
    private static final long VALID_MS = 10_000;
    private final HeadHistory history = new HeadHistory();
    private final MappedSite site;
    private final BannerStore store;
    private final Path frames;
    private final Matrix4d headFromCamera;
    private final ScheduledExecutorService cameraWorker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("banner-localization").factory());
    private final ScheduledExecutorService storeWorker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("banner-database").factory());
    private final ConcurrentLinkedQueue<Publication> pending = new ConcurrentLinkedQueue<>();
    private volatile List<SiteBanner> banners = List.of();
    private volatile Registration active;
    private boolean managementOnly;
    private volatile boolean storageError;
    private String loadedTile;
    private Registration previous;
    private long generation;
    private Path lastPacket;

    private record Registration(String tile, Matrix4d siteFromLocal, long exposure) {}
    private record Publication(String tile, BannerStore.Entry entry) {}
    private record SiteBanner(String payload, Matrix4d sitePose, float width) {}
    public record Mount(double x, double y, double z, double qx, double qy, double qz, double qw) {
        Matrix4d matrix() {
            var q = new Quaterniond(qx, qy, qz, qw);
            if (!Double.isFinite(x + y + z) || !Double.isFinite(q.lengthSquared())
                    || java.lang.Math.abs(q.lengthSquared() - 1) > .0001) {
                throw new IllegalArgumentException("Expected a metric camera-to-head pose and unit quaternion");
            }
            return new Matrix4d().translation(x,y,z).rotate(q.normalize());
        }
    }

    public static BannerScene open(Path database, String userId, boolean stageAvailable) {
        try {
            String location = System.getProperty("mr.site");
            if (location != null) {
                var site = new MappedSite(Path.of(location));
                Path frames = Path.of(Objects.requireNonNull(System.getProperty("mr.frames"), "Set mr.frames"));
                if (!Files.isDirectory(frames)) throw new IOException("Missing frame directory " + frames);
                var calibration = Path.of(Objects.requireNonNull(System.getProperty("mr.cameraMount"), "Set mr.cameraMount"));
                var mount = new ObjectMapper().readValue(calibration.toFile(), Mount.class).matrix();
                return new LocalBannerScene(site, new BannerStore(database, userId, "atlas:" + site.atlas.siteId()), frames, mount);
            }
            if (stageAvailable) {
                String room = System.getProperty("mr.room", "default");
                return new LocalBannerScene(null, new BannerStore(database, userId, "stage:" + room), null, null);
            }
            LOG.info("Local banners require a tracked STAGE space or a mapped site (-Dmr.site)");
        } catch (IOException | SQLException | RuntimeException failure) {
            LOG.warn("Local banners unavailable: {}", failure.getMessage());
        }
        try {
            var scene = new LocalBannerScene(null, new BannerStore(database, userId, "unconfigured"), null, null);
            scene.managementOnly = true;
            return scene;
        } catch (SQLException | IllegalArgumentException failure) {
            LOG.warn("Banner database unavailable", failure);
            return Disabled.INSTANCE;
        }
    }

    private enum Disabled implements BannerScene {
        INSTANCE;
        public boolean localized() { return false; }
        public Status status() { return Status.UNCONFIGURED; }
        public List<Quad> visible(Vector3fc viewer, int limit) { return List.of(); }
        public void publish(String payload, Vector3fc p, Quaternionfc q, float width) {}
        public void observeViewer(Vector3fc p, Quaternionfc q) {}
        public void resetTracking() {}
        public void close() {}
    }

    LocalBannerScene(MappedSite site, BannerStore store, Path frames, Matrix4d headFromCamera) {
        this.site = site;
        this.store = store;
        this.frames = frames;
        this.headFromCamera = headFromCamera;
        if (site != null) cameraWorker.scheduleWithFixedDelay(() -> {
            try { pollCamera(); } catch (Exception e) { LOG.warn("Camera packet rejected: {}", e.getMessage()); }
        }, 0, 150, TimeUnit.MILLISECONDS);
        storeWorker.scheduleWithFixedDelay(this::refresh, 0, 250, TimeUnit.MILLISECONDS);
    }

    private void refresh() {
        try {
            loadNearby();
            storageError = false;
        } catch (SQLException e) {
            if (!storageError) LOG.error("Could not access locally saved banners", e);
            storageError = true;
        }
    }

    @Override public void observeStage(Matrix4dc stageFromLocal) {
        var last = active;
        if (!managementOnly && site == null && (last == null || !last.siteFromLocal.equals(stageFromLocal, 1e-8))) {
            active = new Registration("stage", new Matrix4d(stageFromLocal), 0);
        }
    }

    private void pollCamera() throws IOException {
        Path packet = null;
        long cutoff = System.currentTimeMillis() - 130;
        try (var entries = Files.newDirectoryStream(frames)) {
            for (Path p : entries) {
                if (p.getFileName().toString().startsWith(".") || !Files.isDirectory(p)
                        || (lastPacket != null && p.compareTo(lastPacket) <= 0)
                        || (packet != null && p.compareTo(packet) <= 0)) continue;
                if (Files.getLastModifiedTime(p).toMillis() <= cutoff) packet = p;
            }
        }
        if (packet == null) return;
        lastPacket = packet;
        long epoch;
        synchronized (this) { epoch = generation; }
        CameraPacket frame = CameraPacket.read(packet);
        Matrix4d head = history.stationaryAt(frame.capturedAtMillis());
        if (head == null) return;
        var last = active;
        var fix = site.locate(frame.landmarks(), last == null ? null : last.tile);
        synchronized (this) {
            if (epoch != generation) return;
            if (fix.isEmpty()) {
                previous = null;
                active = null;
                return;
            }
            var hit = fix.get();
            var next = new Registration(hit.tile(), new Matrix4d(hit.siteFromCamera()).mul(head.mul(headFromCamera).invert()),
                    frame.capturedAtMillis());
            boolean consistent = previous != null && next.exposure > previous.exposure
                    && next.exposure - previous.exposure <= VALID_MS
                    && MappedSite.close(previous.siteFromLocal, next.siteFromLocal, .20, 5);
            previous = next;
            if (consistent && !localized()) LOG.info("Visual localization acquired in tile {}", next.tile);
            active = consistent ? next : null;
        }
    }

    public void observeViewer(Vector3fc position, Quaternionfc orientation) {
        if (site != null) history.observe(System.currentTimeMillis(), position, orientation);
    }

    public synchronized void resetTracking() {
        generation++;
        history.clear();
        active = null;
        previous = null;
    }

    private Registration current() {
        var value = active;
        if (value == null || site == null) return value;
        long age = System.currentTimeMillis() - value.exposure;
        return age >= 0 && age <= VALID_MS ? value : null;
    }

    public boolean localized() { return current() != null; }

    public Status status() {
        if (managementOnly) return Status.UNCONFIGURED;
        if (!localized()) return Status.SEARCHING;
        if (storageError) return Status.STORAGE_ERROR;
        return pending.isEmpty() ? Status.READY : Status.SAVING;
    }

    public void publish(String payload, Vector3fc position, Quaternionfc orientation, float width) {
        var fix = current();
        if (fix == null) return;
        var tilePose = spaceFromTile(fix.tile).invert().mul(fix.siteFromLocal)
                .translate(position.x(), position.y(), position.z()).rotate(new Quaterniond(orientation));
        var q = tilePose.getNormalizedRotation(new Quaterniond()).normalize();
        pending.add(new Publication(fix.tile, new BannerStore.Entry(UUID.randomUUID().toString(), payload,
                tilePose.m30(), tilePose.m31(), tilePose.m32(), q.x, q.y, q.z, q.w, width)));
        storeWorker.execute(this::refresh);
    }

    public CompletableFuture<List<Saved>> listSaved() {
        return databaseTask(store::listSaved);
    }

    public CompletableFuture<Void> deleteOne(Saved banner) {
        return databaseTask(() -> {
            store.deleteOne(banner);
            reloadAfterDeletion();
            return null;
        });
    }

    public CompletableFuture<Void> deleteAll() {
        return databaseTask(() -> {
            store.deleteAll();
            banners = List.of();
            loadedTile = null;
            return null;
        });
    }

    private void reloadAfterDeletion() throws SQLException {
        banners = List.of();
        loadedTile = null;
        loadNearby();
    }

    private <T> CompletableFuture<T> databaseTask(Callable<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                flush();
                return action.call();
            } catch (Exception failure) {
                LOG.error("Saved banner operation failed", failure);
                throw new CompletionException(failure);
            }
        }, storeWorker);
    }

    private void flush() throws SQLException {
        for (Publication publication; (publication = pending.peek()) != null; pending.remove()) {
            store.put(publication.tile, publication.entry);
            loadedTile = null;
        }
    }

    private void loadNearby() throws SQLException {
        flush();
        var fix = current();
        if (fix == null || fix.tile.equals(loadedTile)) return;
        var localBanners = new ArrayList<SiteBanner>();
        var tiles = site == null ? List.of(fix.tile) : site.atlas.nearby(
                spaceFromTile(fix.tile).getTranslation(new Vector3d()), 24, Integer.MAX_VALUE);
        for (var item : store.nearby(tiles)) {
            var entry = item.entry();
            var pose = spaceFromTile(item.tile()).translate(entry.x(), entry.y(), entry.z())
                    .rotate(new Quaterniond(entry.qx(), entry.qy(), entry.qz(), entry.qw()));
            localBanners.add(new SiteBanner(entry.payload(), pose, entry.width()));
        }
        banners = List.copyOf(localBanners);
        loadedTile = fix.tile;
    }

    private Matrix4d spaceFromTile(String tile) {
        return site == null ? new Matrix4d() : site.atlas.siteFromTile(tile);
    }

    public List<Quad> visible(Vector3fc viewer, int limit) {
        var fix = current();
        var cached = banners;
        if (fix == null || limit <= 0 || cached.isEmpty()) return List.of();
        var eye = fix.siteFromLocal.transformPosition(new Vector3d(viewer));
        var localFromSite = new Matrix4d(fix.siteFromLocal).invert();
        return cached.stream().filter(b -> distanceSquared(b, eye) <= 12 * 12)
                .sorted(Comparator.comparingDouble(b -> distanceSquared(b, eye))).limit(limit).map(b -> {
                    var pose = new Matrix4d(localFromSite).mul(b.sitePose);
                    return new Quad(b.payload, new Vector3f((float)pose.m30(), (float)pose.m31(), (float)pose.m32()),
                            pose.getNormalizedRotation(new Quaternionf()).normalize(), b.width);
                }).toList();
    }

    private static double distanceSquared(SiteBanner banner, Vector3d eye) {
        return eye.distanceSquared(banner.sitePose.m30(), banner.sitePose.m31(), banner.sitePose.m32());
    }

    public void close() {
        cameraWorker.shutdownNow();
        storeWorker.execute(() -> {
            try { flush(); } catch (SQLException e) { LOG.error("Could not save pending local banners", e); }
            try { store.close(); } catch (SQLException e) { LOG.warn("Could not close the banner database", e); }
        });
        storeWorker.close();
    }
}

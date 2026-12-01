package org.example.banner;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.example.state.ProfileStateStore;
import org.joml.Matrix4d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LocalBannerSceneTest {
    @TempDir Path directory;

    @Test void deletionScopeIncludesOtherRoomsButIsolatesProfilesAndIdenticalIds() throws Exception {
        Path path = directory.resolve("state.db");
        var entry = new BannerStore.Entry("same-id", "same payload", 0, 1, -2, 0, 0, 0, 1, .32f);
        try (var roomA = new BannerStore(path, "operator", "stage:a");
             var roomB = new BannerStore(path, "operator", "stage:b");
             var colleague = new BannerStore(path, "colleague", "stage:a")) {
            roomA.put("stage", entry);
            roomB.put("stage", entry);
            colleague.put("stage", entry);
            var entries = roomA.listSaved();
            assertEquals(2, entries.size());
            roomA.deleteOne(entries.getLast());
            assertEquals(java.util.List.of(entries.getFirst()), roomA.listSaved());
            roomB.deleteAll();
            assertTrue(roomA.listSaved().isEmpty());
            assertEquals(1, colleague.listSaved().size());
        }
    }

    @Test void stagePlacementSurvivesRestartWithADifferentLocalOrigin() throws Exception {
        Path database = directory.resolve("state.db");
        var firstPose = new Matrix4d().translation(2, 0, 3).rotateY(0.35);
        var secondPose = new Matrix4d().translation(-3, 0, 1).rotateY(-0.2);
        var local = new Vector3f(0.5f, 1.4f, -1.5f);
        var orientation = new Quaternionf().rotateX(0.2f);
        try (var profile = ProfileStateStore.open("operator", database);
             var first = LocalBannerScene.open(database, "operator", true)) {
            first.observeStage(firstPose);
            first.publish("inspection", local, orientation, .32f);
        }

        try (var next = LocalBannerScene.open(database, "operator", true)) {
            assertFalse(next.localized());
            next.observeStage(secondPose);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (next.visible(local, 1).isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
            var restored = next.visible(local, 1).getFirst();
            assertEquals("inspection", restored.payload());
            assertEquals(.32f, restored.width());
            var expected = new Matrix4d(secondPose).invert().mul(firstPose)
                    .translate(local.x, local.y, local.z).rotate(new org.joml.Quaterniond(orientation));
            var actual = new Matrix4d().translation(restored.position().x, restored.position().y, restored.position().z)
                    .rotate(new org.joml.Quaterniond(restored.orientation()));
            assertTrue(expected.equals(actual, 1e-5));
            next.resetTracking();
            assertTrue(next.visible(local, 1).isEmpty());
        }
        try (var other = new BannerStore(database, "second operator", "stage:default");
             var differentRoom = new BannerStore(database, "operator", "stage:other")) {
            assertTrue(other.nearby(java.util.List.of("stage")).isEmpty());
            assertTrue(differentRoom.nearby(java.util.List.of("stage")).isEmpty());
        }
    }
}

package org.example.atlas;

import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SiteAtlasTest {
    @TempDir Path directory;

    @Test void chainsMetricTransformsAndReloadsAcrossLargeSite() throws IOException {
        SiteAtlas atlas = SiteAtlas.initialize(directory, "facility", "entry");
        var entryFromNorth = new Matrix4d().translation(500, 2, -100).rotateY(Math.PI / 2);
        var northFromPump = new Matrix4d().translation(10, 0, 0).rotateZ(0.2);
        atlas.addTile("north", "entry", entryFromNorth);
        atlas.addTile("pump", "north", northFromPump);
        var expected = new Matrix4d(entryFromNorth).mul(northFromPump);
        SiteAtlas loaded = SiteAtlas.load(directory);
        assertTrue(expected.equals(loaded.siteFromTile("pump"), 1e-9));
        assertEquals(List.of("north"), loaded.neighbors("pump"));
        var position = expected.getTranslation(new Vector3d());
        assertEquals(List.of("pump", "north"), loaded.nearby(position, 11, 3));
        assertEquals(List.of("pump"), loaded.nearby(position, 11, 1));

        loaded.addOverlap("entry", "pump", expected);
        assertEquals(List.of("entry", "north"), loaded.neighbors("pump"));
        assertThrows(IllegalArgumentException.class, () ->
                loaded.addOverlap("entry", "pump", new Matrix4d(expected).translate(2, 0, 0)));
        assertTrue(expected.equals(SiteAtlas.load(directory).siteFromTile("pump"), 1e-9));
    }

    @Test void retrievesOnlyLocalTilesAcrossANineHectareLayout() throws IOException {
        SiteAtlas atlas = SiteAtlas.initialize(directory, "yard", "0-0");
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 10; z++) {
                if (x == 0 && z == 0) continue;
                String parent = z == 0 ? (x - 1) + "-0" : x + "-" + (z - 1);
                atlas.addTile(x + "-" + z, parent, new Matrix4d().translation(z == 0 ? 30 : 0, 0, z == 0 ? 0 : 30));
            }
        }
        var loaded = SiteAtlas.load(directory);
        assertEquals(121, loaded.tiles().size());
        assertEquals(List.of("10-10"), loaded.nearby(new Vector3d(300, 0, 300), 24, 4));
        assertEquals(5, loaded.nearby(new Vector3d(150, 0, 150), 31, 10).size());
    }

    @Test void concurrentEditorsMergeChangesAndInvalidUpdatesLeaveManifestIntact() throws IOException {
        SiteAtlas first = SiteAtlas.initialize(directory, "site", "a");
        SiteAtlas second = SiteAtlas.load(directory);
        first.addTile("b", "a", new Matrix4d().translation(1, 0, 0));
        second.addTile("c", "a", new Matrix4d().translation(2, 0, 0));
        var manifest = Files.readString(directory.resolve("atlas.json"));
        assertThrows(IllegalArgumentException.class, () -> first.addTile("c", "a", new Matrix4d()));
        assertThrows(IllegalArgumentException.class, () -> first.addTile("d", "missing", new Matrix4d()));
        assertThrows(IllegalArgumentException.class, () -> first.addTile("d", "a", new Matrix4d().scaling(2)));
        assertThrows(IOException.class, () -> SiteAtlas.initialize(directory, "replacement", "a"));
        assertEquals(manifest, Files.readString(directory.resolve("atlas.json")));
        assertEquals(Set.of("a", "b", "c"), SiteAtlas.load(directory).tiles());
    }
}

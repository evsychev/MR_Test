package org.example.xr;

import java.util.List;
import org.example.banner.BannerScene;
import org.example.render.BannerOcclusion;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class BannerPointerTest {
    private final BannerPointer pointer = new BannerPointer();
    private final Quaternionf forward = new Quaternionf();
    private final Vector3f origin = new Vector3f();
    private final BannerOcclusion[] masks = {new BannerOcclusion(), new BannerOcclusion()};

    @Test void nearestVisibleTexelWinsRegardlessOfBannerOrder() {
        var far = new BannerScene.Quad("Far", new Vector3f(0, 0, -3), forward, 1);
        var near = new BannerScene.Quad("Near", new Vector3f(0, 0, -1), forward, 1);
        var banners = List.of(far, near);
        assertEquals(1, pointer.pick(banners, masks, origin, forward));
        masks[1].add(new float[]{-1, 0, .5f, 0, 0, .5f, 0, 1, .5f, -1, 1, .5f},
                new int[]{0, 1, 2, 0, 2, 3}, new Matrix4f(), new Vector3f(0, 0, 1), 1);
        assertEquals(0, pointer.pick(banners, masks, new Vector3f(-.2f, .2f, 0), forward));
        assertEquals(1, pointer.pick(banners, masks, new Vector3f(-.2f, -.2f, 0), forward));
        assertEquals(-1, pointer.pick(banners, masks, new Vector3f(1, 0, 0), forward));
    }

    @Test void rotatedBannerRequiresAForwardHitOnItsFront() {
        var turn = new Quaternionf().rotateY((float) Math.PI / 2);
        var banners = List.of(new BannerScene.Quad("Side", new Vector3f(-2, 0, 0), turn, .4f));
        assertEquals(0, pointer.pick(banners, masks, origin, turn));
        assertEquals(-1, pointer.pick(banners, masks, origin, forward));
        assertEquals(-1, pointer.pick(banners, masks, new Vector3f(-3, 0, 0), turn));
        assertEquals(-1, pointer.pick(banners, masks, new Vector3f(-3, 0, 0), new Quaternionf(turn).conjugate()));
    }
}

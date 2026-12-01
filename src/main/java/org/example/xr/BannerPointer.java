package org.example.xr;

import java.util.List;
import org.example.banner.BannerScene;
import org.example.render.BannerOcclusion;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Picks the nearest visible QR texel along the controller's OpenXR aim ray. */
final class BannerPointer {
    private final Quaternionf inverse = new Quaternionf();
    private final Vector3f origin = new Vector3f();
    private final Vector3f direction = new Vector3f();
    private final Vector3f aim = new Vector3f();

    int pick(List<BannerScene.Quad> banners, BannerOcclusion[] masks, Vector3fc position, Quaternionfc orientation) {
        aim.set(0, 0, -1).rotate(orientation);
        float nearest = Float.POSITIVE_INFINITY;
        int hit = -1;
        for (int i = 0; i < banners.size(); i++) {
            var banner = banners.get(i);
            inverse.set(banner.orientation()).conjugate();
            origin.set(position).sub(banner.position()).rotate(inverse);
            direction.set(aim).rotate(inverse);
            if (direction.z >= -0.00001f || origin.z <= 0) continue;
            float distance = -origin.z / direction.z;
            if (distance >= nearest) continue;
            float u = 0.5f + (origin.x + distance * direction.x) / banner.width();
            float v = 0.5f - (origin.y + distance * direction.y) / banner.width();
            if (u < 0 || u >= 1 || v < 0 || v >= 1 || masks[i].covered(u, v)) continue;
            nearest = distance;
            hit = i;
        }
        return hit;
    }
}

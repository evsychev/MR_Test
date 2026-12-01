package org.example.ui;

import java.util.UUID;
import org.example.banner.BannerScene;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** A free-space placement follows the controller which started it until the next select edge. */
final class BannerPlacement {
    private static final float DISTANCE = 1.5f;
    private int hand = -1;
    private BannerScene.Quad preview;
    private boolean aimed;

    void begin(int hand, String payload) {
        this.hand = hand;
        preview = new BannerScene.Quad(payload.isBlank() ? "urn:uuid:" + UUID.randomUUID() : payload, new Vector3f(), new Quaternionf(), 0.32f);
        aimed = false;
    }

    int hand() {
        return hand;
    }

    void aim(boolean valid, Vector3f origin, Quaternionf orientation) {
        aimed = valid;
        if (valid) {
            preview.orientation().set(orientation);
            preview.position().set(0, 0, -DISTANCE).rotate(orientation).add(origin);
        }
    }

    BannerScene.Quad preview() {
        return aimed ? preview : null;
    }

    void end() {
        hand = -1;
        aimed = false;
        preview = null;
    }
}

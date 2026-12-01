package org.example.banner;

import java.util.List;

import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Nonblocking view of locally saved banners in the current OpenXR LOCAL reference space. */
public interface BannerScene extends AutoCloseable {
    record Quad(String payload, Vector3f position, Quaternionf orientation, float width) {}

    enum Status { UNCONFIGURED, SEARCHING, READY, SAVING, STORAGE_ERROR }
    default Status status() { return localized() ? Status.READY : Status.SEARCHING; }

    boolean localized();
    List<Quad> visible(Vector3fc viewer, int limit);
    void publish(String payload, Vector3fc position, Quaternionfc orientation, float width);
    void observeViewer(Vector3fc position, Quaternionfc orientation);
    default void observeStage(org.joml.Matrix4dc stageFromLocal) {}
    void resetTracking();
    @Override void close();
}

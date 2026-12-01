package org.example.mapping;

import java.util.ArrayDeque;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Quaternionfc;
import org.joml.Vector3fc;

/** Match wall-clock camera exposures only inside an observed stationary interval.
 * Predicted OpenXR display poses are not precise exposure-time motion samples. */
public final class HeadHistory {
    private record Sample(long time, Matrix4d pose) {}
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    public synchronized void observe(long time, Vector3fc position, Quaternionfc orientation) {
        if (!samples.isEmpty() && samples.getLast().time > time) samples.clear();
        if (!samples.isEmpty() && time - samples.getLast().time < 15) return;
        samples.addLast(new Sample(time, new Matrix4d().translation(position.x(), position.y(), position.z())
                .rotate(new Quaterniond(orientation))));
        while (time - samples.getFirst().time > 5000) samples.removeFirst();
    }

    public synchronized Matrix4d stationaryAt(long time) {
        Sample before = null;
        long last = -1;
        for (Sample sample : samples) {
            if (sample.time <= time - 100) {
                before = sample;
            } else if (before != null) {
                if (sample.time - last > 80 || before.time < time - 180 || sample.time > time + 180
                        || !MappedSite.close(before.pose, sample.pose, .015, 1.5)) return null;
                if (sample.time >= time + 100) return new Matrix4d(sample.pose);
            }
            last = sample.time;
        }
        return null;
    }

    public synchronized void clear() { samples.clear(); }
}

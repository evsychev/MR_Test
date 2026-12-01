package org.example.vision;

import org.joml.Matrix3d;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;

/** Metric RGB-D keyframes. Coordinates are right-handed OpenXR camera axes, in meters. */
public final class VisualMap {
    private VisualMap() {}

    public record Intrinsics(double fx, double fy, double cx, double cy) {
        public Intrinsics {
            if (!Double.isFinite(fx) || !Double.isFinite(fy) || fx <= 0 || fy <= 0
                    || !Double.isFinite(cx) || !Double.isFinite(cy)) {
                throw new IllegalArgumentException("Invalid rectified camera intrinsics");
            }
        }
    }

    public record Landmark(double x, double y, double z, String descriptor) {
        public Landmark {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || descriptor == null || descriptor.length() != 64) {
                throw new IllegalArgumentException("Invalid visual landmark");
            }
            for (int i = 0; i < descriptor.length(); i++) {
                if (!HexFormat.isHexDigit(descriptor.charAt(i))) {
                    throw new IllegalArgumentException("Invalid binary descriptor");
                }
            }
        }
        public Vector3d position() { return new Vector3d(x, y, z); }
    }

    public record Match(Landmark target, Landmark source) {}
    public record Alignment(Matrix4d targetFromSource, int inliers, double rmsMeters) {}

    /** Depth must be optical-axis depth co-registered to each rectified RGB pixel, not ray length. */
    public static List<Landmark> capture(BufferedImage rgb, float[] depthMeters, Intrinsics camera) {
        Objects.requireNonNull(camera);
        int width = rgb.getWidth();
        if (depthMeters.length != Math.multiplyExact(width, rgb.getHeight())) {
            throw new IllegalArgumentException("Depth resolution must match color resolution");
        }
        var result = new ArrayList<Landmark>();
        for (var f : ImageFeatures.extract(rgb)) {
            double depth = depthMeters[f.y() * width + f.x()];
            if (!Double.isFinite(depth) || depth <= 0) continue;
            result.add(new Landmark((f.x() - camera.cx) / camera.fx * depth,
                    (camera.cy - f.y()) / camera.fy * depth, -depth, f.descriptor()));
        }
        return List.copyOf(result);
    }

    public static List<Landmark> transform(List<Landmark> points, Matrix4dc transform) {
        return points.stream().map(p -> {
            Vector3d v = transform.transformPosition(p.position());
            return new Landmark(v.x, v.y, v.z, p.descriptor);
        }).toList();
    }

    /** Cross-checked nearest neighbor with a ratio test in both directions. */
    public static List<Match> correspondences(List<Landmark> target, List<Landmark> source) {
        var targetDescriptors = unpack(target);
        var sourceDescriptors = unpack(source);
        var forward = new Neighbors(source.size());
        var reverse = new Neighbors(target.size());
        for (int s = 0; s < source.size(); s++) {
            for (int t = 0; t < target.size(); t++) {
                int distance = 0;
                for (int k = 0; k < 4; k++) {
                    distance += Long.bitCount(sourceDescriptors[s][k] ^ targetDescriptors[t][k]);
                }
                forward.consider(s, t, distance);
                reverse.consider(t, s, distance);
            }
        }
        var result = new ArrayList<Match>();
        for (int s = 0; s < source.size(); s++) {
            int t = forward.match(s);
            if (t >= 0 && reverse.match(t) == s) result.add(new Match(target.get(t), source.get(s)));
        }
        return List.copyOf(result);
    }

    private static long[][] unpack(List<Landmark> points) {
        long[][] words = new long[points.size()][4];
        for (int i = 0; i < words.length; i++) {
            String hex = points.get(i).descriptor;
            for (int j = 0; j < 4; j++) words[i][j] = Long.parseUnsignedLong(hex, j * 16, (j + 1) * 16, 16);
        }
        return words;
    }

    private static final class Neighbors {
        private final int[] nearest;
        private final int[] best;
        private final int[] second;

        Neighbors(int count) {
            nearest = new int[count];
            best = new int[count];
            second = new int[count];
            Arrays.fill(best, 257);
            Arrays.fill(second, 257);
        }

        void consider(int i, int candidate, int distance) {
            if (distance < best[i]) {
                second[i] = best[i];
                best[i] = distance;
                nearest[i] = candidate;
            } else if (distance < second[i]) second[i] = distance;
        }

        int match(int i) {
            return best[i] <= 56 && best[i] * 5 < second[i] * 4 ? nearest[i] : -1;
        }
    }

    /** Estimate a rigid transform from descriptor matches with geometric consensus. */
    public static Optional<Alignment> align(List<Landmark> target, List<Landmark> source) {
        List<Match> matches = correspondences(target, source);
        int required = Math.max(8, (matches.size() + 2) / 3);
        if (matches.size() < required) return Optional.empty();
        var random = new Random(0xAB31);
        Matrix4d winner = null;
        int bestCount = required - 1;
        double bestError = Double.POSITIVE_INFINITY;
        for (int iteration = 0; iteration < 256; iteration++) {
            Match a = matches.get(random.nextInt(matches.size()));
            Match b = matches.get(random.nextInt(matches.size()));
            Match c = matches.get(random.nextInt(matches.size()));
            Matrix3d from = basis(a.source, b.source, c.source);
            Matrix3d to = basis(a.target, b.target, c.target);
            if (from == null || to == null) continue;
            Matrix3d rotation = to.mul(from.transpose());
            Vector3d translation = a.target.position().sub(rotation.transform(a.source.position()));
            Matrix4d pose = new Matrix4d().set(rotation).setTranslation(translation);
            int count = 0;
            double error = 0;
            for (Match match : matches) {
                double squared = squaredResidual(match, pose);
                if (squared <= 0.075 * 0.075) {
                    count++;
                    error += squared;
                }
            }
            if (count >= required && (count > bestCount || count == bestCount && error < bestError)) {
                winner = pose;
                bestCount = count;
                bestError = error;
                if (count == matches.size() && error < 1e-12) break;
            }
        }
        if (winner == null) return Optional.empty();
        var inliers = new ArrayList<Match>(bestCount);
        for (Match match : matches) {
            if (squaredResidual(match, winner) <= 0.075 * 0.075) inliers.add(match);
        }
        Matrix4d refined = refine(inliers, winner);
        double rms = Math.sqrt(inliers.stream().mapToDouble(m -> squaredResidual(m, refined)).average().orElseThrow());
        return Optional.of(new Alignment(refined, inliers.size(), rms));
    }

    private static double squaredResidual(Match match, Matrix4d pose) {
        Landmark s = match.source;
        Landmark t = match.target;
        double dx = pose.m00()*s.x + pose.m10()*s.y + pose.m20()*s.z + pose.m30() - t.x;
        double dy = pose.m01()*s.x + pose.m11()*s.y + pose.m21()*s.z + pose.m31() - t.y;
        double dz = pose.m02()*s.x + pose.m12()*s.y + pose.m22()*s.z + pose.m32() - t.z;
        return dx*dx + dy*dy + dz*dz;
    }

    private static Matrix3d basis(Landmark a, Landmark b, Landmark c) {
        Vector3d x = b.position().sub(a.position());
        if (x.length() < 0.15) return null;
        x.normalize();
        Vector3d z = x.cross(c.position().sub(a.position()), new Vector3d());
        if (z.length() < 0.15) return null;
        z.normalize();
        return new Matrix3d().setColumn(0, x).setColumn(1, z.cross(x, new Vector3d())).setColumn(2, z);
    }

    // Horn's unit-quaternion absolute orientation, initialized with the RANSAC consensus pose.
    private static Matrix4d refine(List<Match> matches, Matrix4d initial) {
        var cs = new Vector3d();
        var ct = new Vector3d();
        for (Match m : matches) {
            cs.add(m.source.x, m.source.y, m.source.z);
            ct.add(m.target.x, m.target.y, m.target.z);
        }
        cs.div(matches.size());
        ct.div(matches.size());
        double[][] h = new double[3][3];
        for (Match m : matches) {
            var s = m.source.position().sub(cs);
            var t = m.target.position().sub(ct);
            for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) h[i][j] += s.get(i) * t.get(j);
        }
        double xx=h[0][0], xy=h[0][1], xz=h[0][2], yx=h[1][0], yy=h[1][1], yz=h[1][2];
        double zx=h[2][0], zy=h[2][1], zz=h[2][2];
        double[][] k = {
                {xx+yy+zz, yz-zy, zx-xz, xy-yx},
                {yz-zy, xx-yy-zz, xy+yx, zx+xz},
                {zx-xz, xy+yx, yy-xx-zz, yz+zy},
                {xy-yx, zx+xz, yz+zy, zz-xx-yy}
        };
        double shift = 0;
        for (double[] row : k) {
            double sum = 0;
            for (double v : row) sum += Math.abs(v);
            shift = Math.max(shift, sum);
        }
        Quaterniond rotation = initial.getNormalizedRotation(new Quaterniond());
        double[] q = {rotation.w, rotation.x, rotation.y, rotation.z};
        double[] next = new double[4];
        for (int step = 0; step < 60; step++) {
            double lengthSquared = 0;
            for (int i = 0; i < 4; i++) {
                next[i] = shift * q[i];
                for (int j = 0; j < 4; j++) next[i] += k[i][j] * q[j];
                lengthSquared += next[i] * next[i];
            }
            if (lengthSquared == 0) return initial;
            double length = Math.sqrt(lengthSquared);
            for (int i = 0; i < 4; i++) q[i] = next[i] / length;
        }
        rotation.set(q[1], q[2], q[3], q[0]);
        return new Matrix4d().translationRotate(ct.sub(rotation.transform(cs)), rotation);
    }
}

package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Box;

import java.util.List;

public enum TileFace {
    // Each corner: bit 0 = high X, bit 1 = high Y, bit 2 = high Z. Outward winding.
    DOWN(1, false, 4, 0, 1, 5),
    UP(1, true, 2, 6, 7, 3),
    NORTH(2, false, 1, 0, 2, 3),
    SOUTH(2, true, 4, 5, 7, 6),
    WEST(0, false, 0, 4, 6, 2),
    EAST(0, true, 5, 1, 3, 7);

    public static final List<TileFace> ALL = List.of(values());
    public final int axis;
    public final boolean positive;
    private final int[] corners;

    TileFace(int axis, boolean positive, int... corners) {
        this.axis = axis;
        this.positive = positive;
        this.corners = corners;
    }

    public boolean covered(Box box, List<Box> others) {
        if (others.size() == 1 || box.tilt() != null) return false;
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        for (int i = 0; i < others.size(); i++) {
            Box other = others.get(i);
            if (other.tilt() != null) continue;
            if (positive ? box.max(axis) != other.min(axis) : box.min(axis) != other.max(axis)) continue;
            // Only eliminate whole faces shared with the same material; never seal a cutout with a transparent box.
            if (other.min(a) <= box.min(a) && other.max(a) >= box.max(a)
                    && other.min(b) <= box.min(b) && other.max(b) >= box.max(b)
                    && other.material().equals(box.material())) return true;
        }
        return false;
    }

    public boolean fill(Box box, int triangle, float[] x, float[] y, float[] z, float[] u, float[] v) {
        Tilt tilt = box.tilt();
        int start = 0;
        ClippedMesh mesh = tilt == null ? null : tilt.mesh();
        if (tilt != null && mesh == null) {
            // CreativeCore starts vertical faces one corner earlier than our axis-aligned quads.
            // Rotate by one for an inverted diagonal, then by two for the second triangle.
            start = ((axis == 1 ? 0 : 3) + ((tilt.flips() >> ordinal()) & 1) + triangle * 2) & 3;
            if (!tilt.hasArea(corners[start], corners[(start + 1) & 3], corners[(start + 2) & 3])) return false;
        }
        for (int i = 0; i < 4; i++) {
            // Repeat the last vertex to encode a single triangle.
            int c = corners[tilt == null ? i : (start + Math.min(i, 2)) & 3];
            if (mesh != null) {
                int p = mesh.vertex(triangle, i);
                x[i] = (p & 511) / 256f;
                y[i] = ((p >>> 9) & 511) / 256f;
                z[i] = (p >>> 18) / 256f;
            } else if (tilt == null) {
                x[i] = ((c & 1) == 0 ? box.min(0) : box.max(0)) / 256f;
                y[i] = ((c & 2) == 0 ? box.min(1) : box.max(1)) / 256f;
                z[i] = ((c & 4) == 0 ? box.min(2) : box.max(2)) / 256f;
            } else {
                x[i] = tilt.coordinate(c, 0) / 256f;
                y[i] = tilt.coordinate(c, 1) / 256f;
                z[i] = tilt.coordinate(c, 2) / 256f;
            }
            // Crop in block space rather than stretching the entire sprite over every strip.
            u[i] = switch (this) {
                case NORTH -> 1 - x[i];
                case EAST -> 1 - z[i];
                case WEST -> z[i];
                default -> x[i];
            };
            v[i] = switch (this) {
                case UP -> z[i];
                case DOWN -> 1 - z[i];
                default -> 1 - y[i];
            };
        }
        return true;
    }
}

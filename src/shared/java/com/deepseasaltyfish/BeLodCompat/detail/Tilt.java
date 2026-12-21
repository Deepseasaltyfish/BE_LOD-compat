package com.deepseasaltyfish.BeLodCompat.detail;

/** Four pairs of 27-bit XYZ points; immutable even when shared across DH workers. */
public record Tilt(long a, long b, long c, long d, int flips, ClippedMesh mesh) {
    Tilt(long a, long b, long c, long d, int flips) { this(a, b, c, d, flips, null); }
    static Tilt clipped(ClippedMesh mesh) { return new Tilt(0, 0, 0, 0, 0, mesh); }
    // CreativeCore BoxCorner: EUN, EUS, EDN, EDS, WUN, WUS, WDN, WDS -> XYZ high bits.
    private static final int[] CORNER = {3, 7, 1, 5, 2, 6, 0, 4};

    public static Tilt decode(int[] values, int start, int grid) {
        int indicator = values[start + 6];
        if (indicator >= 0) return null; // legacy slices have no corner mask
        int count = Integer.bitCount(indicator & 0xffffff);
        if (values.length != start + 7 + (count + 1) / 2) return null;
        for (int axis = 0; axis < 3; axis++) {
            int min = values[start + axis], max = values[start + axis + 3];
            if (min < 0 || max > grid || min >= max) return null;
        }
        long[] pairs = new long[4];
        int active = 0;
        for (int i = 0; i < 8; i++) {
            int corner = CORNER[i];
            for (int axis = 0; axis < 3; axis++) {
                int min = values[start + axis], max = values[start + axis + 3];
                int point = (corner & (1 << axis)) == 0 ? min : max;
                if ((indicator & (1 << (3 * i + axis))) != 0) {
                    int word = values[start + 7 + active / 2];
                    point += (short)((active++ & 1) == 0 ? word >>> 16 : word);
                }
                // Outside control points require LT's clipping planes, not clamped vertices.
                if (point < min || point > max) return TileClipper.clip(values, start, grid);
                int q = (point * 256 + grid / 2) / grid;
                pairs[corner / 2] |= (long)q << ((corner % 2) * 27 + axis * 9);
            }
        }
        return new Tilt(pairs[0], pairs[1], pairs[2], pairs[3], (indicator >>> 24) & 63);
    }

    public int coordinate(int corner, int axis) {
        long pair = switch (corner / 2) { case 0 -> a; case 1 -> b; case 2 -> c; default -> d; };
        return (int)(pair >>> ((corner % 2) * 27 + axis * 9)) & 511;
    }

    boolean hasArea(int i, int j, int k) {
        int x = coordinate(i, 0), y = coordinate(i, 1), z = coordinate(i, 2);
        int ax = coordinate(j, 0) - x, ay = coordinate(j, 1) - y, az = coordinate(j, 2) - z;
        int bx = coordinate(k, 0) - x, by = coordinate(k, 1) - y, bz = coordinate(k, 2) - z;
        return ay * bz != az * by || az * bx != ax * bz || ax * by != ay * bx;
    }
}

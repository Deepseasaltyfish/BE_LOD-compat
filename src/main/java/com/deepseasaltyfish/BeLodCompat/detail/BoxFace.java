package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Box;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockFaceTexture;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhBlockModelQuad;
import com.seibel.distanthorizons.core.enums.EDhDirection;

import java.util.List;

/** Geometry only. DH uses the tile ID passed to addModelQuad, not the quad's source texture. */
public enum BoxFace {
    // Each corner: bit 0 = high X, bit 1 = high Y, bit 2 = high Z. Outward winding.
    DOWN(EDhDirection.DOWN, 1, false, 4, 0, 1, 5),
    UP(EDhDirection.UP, 1, true, 2, 6, 7, 3),
    NORTH(EDhDirection.NORTH, 2, false, 1, 0, 2, 3),
    SOUTH(EDhDirection.SOUTH, 2, true, 4, 5, 7, 6),
    WEST(EDhDirection.WEST, 0, false, 0, 4, 6, 2),
    EAST(EDhDirection.EAST, 0, true, 5, 1, 3, 7);

    static final BoxFace[] ALL = values();
    private static final BlockFaceTexture WHITE = BlockFaceTexture.createSolidColor(-1);
    final EDhDirection direction;
    final int axis;
    final boolean positive;
    private final int[] corners;

    BoxFace(EDhDirection direction, int axis, boolean positive, int... corners) {
        this.direction = direction;
        this.axis = axis;
        this.positive = positive;
        this.corners = corners;
    }

    boolean covered(Box box, List<Box> others) {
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

    DhBlockModelQuad quad(Box box) {
        return quad(box, -1);
    }

    DhBlockModelQuad quad(Box box, int triangle) {
        Tilt tilt = box.tilt();
        int start = 0;
        ClippedMesh mesh = tilt == null ? null : tilt.mesh();
        if (tilt != null && mesh == null) {
            // CreativeCore starts vertical faces one corner earlier than our axis-aligned quads.
            // Rotate by one for an inverted diagonal, then by two for the second triangle.
            start = ((axis == 1 ? 0 : 3) + ((tilt.flips() >> ordinal()) & 1) + triangle * 2) & 3;
            if (!tilt.hasArea(corners[start], corners[(start + 1) & 3], corners[(start + 2) & 3])) return null;
        }
        float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
        for (int i = 0; i < 4; i++) {
            // DH accepts quads only. Repeat the last vertex to encode a single triangle.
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
        return new DhBlockModelQuad(x, y, z, u, v, WHITE, null, false, null, true);
    }
}

package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Box;
import com.deepseasaltyfish.BeLodCompat.detail.TileFace;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockFaceTexture;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhBlockModelQuad;
import com.seibel.distanthorizons.core.enums.EDhDirection;

import java.util.List;

/** Geometry only. DH uses the tile ID passed to addModelQuad, not the quad's source texture. */
public enum BoxFace {
    DOWN, UP, NORTH, SOUTH, WEST, EAST;

    static final BoxFace[] ALL = values();
    private static final BlockFaceTexture WHITE = BlockFaceTexture.createSolidColor(-1);
    private final TileFace geometry = TileFace.valueOf(name());
    final EDhDirection direction = EDhDirection.valueOf(name());
    final int axis = geometry.axis;
    final boolean positive = geometry.positive;

    boolean covered(Box box, List<Box> others) {
        return geometry.covered(box, others);
    }

    DhBlockModelQuad quad(Box box) {
        return quad(box, -1);
    }

    DhBlockModelQuad quad(Box box, int triangle) {
        float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
        if (!geometry.fill(box, triangle, x, y, z, u, v)) return null;
        return new DhBlockModelQuad(x, y, z, u, v, WHITE, null, false, null, true);
    }
}

package com.deepseasaltyfish.BeLodCompat.voxy.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.detail.TileFace;
import me.cortex.voxy.api.SectionModelProvider.Material;
import me.cortex.voxy.api.SectionModelProvider.VertexSink;
import net.minecraft.core.Direction;

final class ModelQuad {
    static final ThreadLocal<ModelQuad> LOCAL = ThreadLocal.withInitial(ModelQuad::new);
    private final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];

    void emit(VertexSink sink, Material material, TileFace face, DetailSnapshot.Box box, int part) {
        if (!face.fill(box, part, x, y, z, u, v)) return;
        Direction direction = Direction.from3DDataValue(face.ordinal());
        for (int i = 0; i < 4; i++) sink.vertex(material, direction, x[i], y[i], z[i], u[i], v[i]);
    }
}

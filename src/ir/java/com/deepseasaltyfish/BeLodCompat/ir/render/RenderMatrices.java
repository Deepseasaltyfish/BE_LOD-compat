package com.deepseasaltyfish.BeLodCompat.ir.render;

import org.joml.Matrix4fc;
import util.Matrix4;

public final class RenderMatrices {
    private RenderMatrices() {}

    public static Matrix4 toUmc(Matrix4fc m) {
        return new Matrix4(m.m00(),m.m10(),m.m20(),m.m30(), m.m01(),m.m11(),m.m21(),m.m31(),
                m.m02(),m.m12(),m.m22(),m.m32(), m.m03(),m.m13(),m.m23(),m.m33());
    }
}

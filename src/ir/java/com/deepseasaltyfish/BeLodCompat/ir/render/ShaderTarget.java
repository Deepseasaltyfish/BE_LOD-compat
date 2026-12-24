package com.deepseasaltyfish.BeLodCompat.ir.render;

// UMC's bind applies an entity shader, which also binds the *vanilla* depth target
// under Iris. Select the LOD target only after bind, immediately before the draw.
@FunctionalInterface
public interface ShaderTarget {
    boolean bind();

    /** Clear a per-draw shader before UMC restores its own render state. */
    default void unbind() {}
}

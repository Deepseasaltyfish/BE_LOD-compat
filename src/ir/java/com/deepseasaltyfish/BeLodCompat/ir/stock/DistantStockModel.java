package com.deepseasaltyfish.BeLodCompat.ir.stock;

import cam72cam.immersiverailroading.model.StockModel;
import cam72cam.immersiverailroading.registry.EntityRollingStockDefinition;
import cam72cam.mod.render.common.ModelConfig;
import cam72cam.mod.render.opengl.RenderState;
import com.deepseasaltyfish.BeLodCompat.ir.render.ShaderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;

/** Plain IR model, per-car livery and the definition's recommended gauge. UMC owns the mesh. */
final class DistantStockModel {
    private final double scale;
    final double radius;
    private int[] drawRanges;

    DistantStockModel(EntityRollingStockDefinition def) {
        scale = def.recommended_gauge == null ? 1 : def.recommended_gauge.scale();
        radius = StockMesh.of(def.getModel()).radius() * scale + 1;
    }

    boolean draw(EntityRollingStockDefinition def, RenderState state, String texture, boolean reverse,
                 ShaderTarget target) {
        var config = new ModelConfig().variant(texture == null ? "" : texture).lod(StockModel.LOD_SMALL);
        // Leave depth_test unset: UMC applies the state again when drawing a subset of groups.
        state.cull_face(false).scale(scale, scale, scale);
        try (var binding = StockMesh.renderer(def.getModel()).bind(config, state)) {
            if (!binding.isLoaded()) return false;
            // VBO.bind calls entityCutout.setupRenderState(), replacing any earlier depth function.
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(reverse ? GL11.GL_GEQUAL : GL11.GL_LEQUAL);
            try {
                if (target == null) {
                    binding.enqueueOpaque(def.itemGroups);
                } else {
                    // enqueueOpaque pushes RenderContext a second time, rebinding MC depth.
                    // Use the same sorted, contiguous face ranges on the already-bound UMC mesh.
                    if (drawRanges == null) {
                        drawRanges = StockMesh.of(def.getModel()).ranges(def.itemGroups);
                    }
                    if (drawRanges.length == 0 || !target.bind()) return false;
                    try {
                        for (int i = 0; i < drawRanges.length; i += 2) {
                            GL11.glDrawArrays(GL11.GL_TRIANGLES, drawRanges[i], drawRanges[i + 1]);
                        }
                    } finally {
                        target.unbind();
                    }
                }
            } finally {
                if (reverse) RenderSystem.depthFunc(GL11.GL_LEQUAL);
            }
            return true;
        }
    }
}

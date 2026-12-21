package com.deepseasaltyfish.BeLodCompat.ir.stock;

import cam72cam.immersiverailroading.model.StockModel;
import cam72cam.immersiverailroading.registry.EntityRollingStockDefinition;
import cam72cam.mod.render.common.ModelConfig;
import cam72cam.mod.render.common.ModelRenderer;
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
        var mesh = def.getModel().model;
        var min = mesh.minOfGroups(mesh.groups());
        var max = mesh.maxOfGroups(mesh.groups());
        double dx = Math.max(Math.abs(min.x), Math.abs(max.x));
        double dy = Math.max(Math.abs(min.y), Math.abs(max.y));
        double dz = Math.max(Math.abs(min.z), Math.abs(max.z));
        radius = Math.sqrt(dx * dx + dy * dy + dz * dz) * scale + 1;
    }

    private static int[] ranges(EntityRollingStockDefinition def) {
        var groups = def.getModel().model.getGroups();
        int[] ranges = new int[def.itemGroups.size() * 2];
        int used = 0;
        for (String name : def.itemGroups.stream().sorted().toList()) {
            var group = groups.get(name);
            if (group == null || group.faceEnd < group.faceStart) continue;
            int first = group.faceStart * 3;
            int count = (group.faceEnd - group.faceStart + 1) * 3;
            if (used != 0 && ranges[used - 2] + ranges[used - 1] == first) {
                ranges[used - 1] += count;
            } else {
                ranges[used++] = first;
                ranges[used++] = count;
            }
        }
        return java.util.Arrays.copyOf(ranges, used);
    }

    boolean draw(EntityRollingStockDefinition def, RenderState state, String texture, boolean reverse,
                 ShaderTarget target) {
        var config = new ModelConfig().variant(texture == null ? "" : texture).lod(StockModel.LOD_SMALL);
        // Leave depth_test unset: UMC applies the state again when drawing a subset of groups.
        state.cull_face(false).scale(scale, scale, scale);
        try (var binding = ModelRenderer.getRendererFor(def.getModel().model).bind(config, state)) {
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
                    if (drawRanges == null) drawRanges = ranges(def);
                    if (drawRanges.length == 0 || !target.bind()) return false;
                    for (int i = 0; i < drawRanges.length; i += 2) {
                        GL11.glDrawArrays(GL11.GL_TRIANGLES, drawRanges[i], drawRanges[i + 1]);
                    }
                }
            } finally {
                if (reverse) RenderSystem.depthFunc(GL11.GL_LEQUAL);
            }
            return true;
        }
    }
}

package com.deepseasaltyfish.BeLodCompat.rail;

import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.opengl.RenderContext;
import cam72cam.mod.render.opengl.RenderState;
import cam72cam.mod.render.opengl.VBO;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import util.Matrix4;

import java.util.ArrayList;

import static org.lwjgl.opengl.GL32.*;

/** Replay this frame's ready DH rails into vanilla depth before DH mixes the two images. */
final class RailBridge {
    private record Entry(VBO vbo, Vec3d origin) {}
    private final ArrayList<Entry> entries = new ArrayList<>();
    private float start, end;
    private boolean prepared, consumed, disabled;
    private long nextLog;

    void beginFrame() {
        if (prepared && !consumed && !entries.isEmpty()) log("no terrain stage", 0);
        entries.clear();
        prepared = consumed = false;
        if (!ModConfigs.distantRailVanillaBridge) disabled = false;
    }

    boolean prepare(double start, double end) {
        if (disabled || !ModConfigs.distantRailVanillaBridge || RailIntegration.bridgeShader == null
                || !(end > start)) return false;
        this.start = (float) start;
        this.end = (float) end;
        prepared = true;
        return true;
    }

    void add(VBO vbo, Vec3d origin) {
        entries.add(new Entry(vbo, origin));
    }

    void afterTerrain(RenderLevelStageEvent event) {
        if (!prepared || consumed || !ModConfigs.distantRailModels || !ModConfigs.distantRailVanillaBridge) return;
        // Both stages precede the DH 3.4 opaque fade at the head of the cutout layer.
        var stage = event.getStage();
        if (stage != RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS
                && stage != RenderLevelStageEvent.Stage.AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS) return;
        var mc = Minecraft.getInstance();
        if (event.getLevelRenderer() != mc.levelRenderer || glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
                != mc.getMainRenderTarget().frameBufferId) return;
        consumed = true;
        ShaderInstance shader = RailIntegration.bridgeShader;
        if (entries.isEmpty() || shader == null) {
            log(stage.toString(), 0);
            return;
        }
        try (var saved = new DistantRailDepth.DrawState()) {
            var camera = event.getCamera().getPosition();
            var state = new RenderState();
            state.projection().set(matrix(event.getProjectionMatrix()));
            state.model_view().set(matrix(event.getModelViewMatrix()));
            state.translate(-camera.x, -camera.y, -camera.z).stage(RenderContext.Stage.BLOCK)
                    .depth_test(true).depth_mask(true).lightmap(0, 1);
            // Use the vanilla projection, not DH's reversed depth convention.
            int depth = event.getProjectionMatrix().m32() > 0 ? GL_GREATER : GL_LESS;
            shader.safeGetUniform("BandSquared").set(start * start, end * end);
            int drawn = 0;
            for (var entry : entries) {
                var local = state.clone().translate(entry.origin);
                try (var binding = entry.vbo.bind(local, false)) {
                    if (!binding.isLoaded()) continue;
                    // Binding owns the mesh, textures, matrices and lightmap. Only substitute the
                    // program for this draw, without changing UMC's shared shader or its resources.
                    shader.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, RenderSystem.getModelViewMatrix(),
                            RenderSystem.getProjectionMatrix(), mc.getWindow());
                    try {
                        shader.apply();
                        RenderSystem.depthFunc(depth);
                        binding.draw();
                        drawn++;
                    } finally {
                        RenderSystem.depthFunc(GL_LEQUAL);
                        shader.clear();
                    }
                }
            }
            log(stage.toString(), drawn);
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            ModCore.info("[IR-Distant] Vanilla rail bridge disabled: %s", error.toString());
        }
    }

    private void log(String stage, int drawn) {
        if (!ModConfigs.distantRailDebug || System.nanoTime() < nextLog) return;
        nextLog = System.nanoTime() + 5_000_000_000L;
        ModCore.info("[IR-Distant] Bridge stage=%s band=%.1f..%.1f queued=%d drawn=%d",
                stage, start, end, entries.size(), drawn);
    }

    private static Matrix4 matrix(Matrix4f m) {
        return new Matrix4(m.m00(),m.m10(),m.m20(),m.m30(), m.m01(),m.m11(),m.m21(),m.m31(),
                m.m02(),m.m12(),m.m22(),m.m32(), m.m03(),m.m13(),m.m23(),m.m33());
    }
}

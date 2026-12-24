package com.deepseasaltyfish.BeLodCompat.dh.ir;

import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.opengl.RenderContext;
import cam72cam.mod.render.opengl.RenderState;
import cam72cam.mod.render.opengl.VBO;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.ir.rail.DistantRailRender;
import com.deepseasaltyfish.BeLodCompat.ir.render.DrawState;
import com.deepseasaltyfish.BeLodCompat.ir.render.RenderMatrices;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.util.ArrayList;
import java.util.function.Supplier;

import static org.lwjgl.opengl.GL32.*;

/** Replay this frame's ready DH rails into vanilla depth before DH mixes the two images. */
public final class RailBridge implements DistantRailRender.Bridge {
    private record Entry(VBO vbo, Vec3d origin) {}
    private final ArrayList<Entry> entries = new ArrayList<>();
    private float start, end;
    private boolean prepared, consumed, disabled;
    private long nextLog;

    private final Supplier<ShaderInstance> bridgeShader;

    public RailBridge(Supplier<ShaderInstance> bridgeShader) {
        this.bridgeShader = bridgeShader;
    }

    public void beginFrame() {
        if (prepared && !consumed && !entries.isEmpty()) log("no terrain stage", 0);
        entries.clear();
        prepared = consumed = false;
        if (!ModConfigs.distantRailVanillaBridge) disabled = false;
    }

    @Override public boolean prepare(double start, double end) {
        if (disabled || !ModConfigs.distantRailVanillaBridge || bridgeShader.get() == null
                || !(end > start)) return false;
        this.start = (float) start;
        this.end = (float) end;
        prepared = true;
        return true;
    }

    @Override public void add(VBO vbo, Vec3d origin) {
        entries.add(new Entry(vbo, origin));
    }

    // Use the same world-space lighting for the DH mesh and its vanilla transition.
    // Iris owns its own shader and never enters this path.
    @Override public void drawDistant(VBO.Binding binding) {
        var shader = bridgeShader.get();
        if (shader == null) {
            binding.draw();
            return;
        }
        shader.safeGetUniform("BandSquared").set(0f, 0f);
        drawRail(binding, shader);
    }

    private static void drawRail(VBO.Binding binding, ShaderInstance shader) {
        shader.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, RenderSystem.getModelViewMatrix(),
                RenderSystem.getProjectionMatrix(), Minecraft.getInstance().getWindow());
        try {
            shader.apply();
            binding.draw();
        } finally {
            shader.clear();
        }
    }

    public void afterTerrain(RenderLevelStageEvent event) {
        if (!prepared || consumed || !ModConfigs.distantRailModels || !ModConfigs.distantRailVanillaBridge) return;
        // Both stages precede the DH 3.4 opaque fade at the head of the cutout layer.
        var stage = event.getStage();
        if (stage != RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS
                && stage != RenderLevelStageEvent.Stage.AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS) return;
        var mc = Minecraft.getInstance();
        if (event.getLevelRenderer() != mc.levelRenderer || glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
                != mc.getMainRenderTarget().frameBufferId) return;
        consumed = true;
        ShaderInstance shader = bridgeShader.get();
        if (entries.isEmpty() || shader == null) {
            log(stage.toString(), 0);
            return;
        }
        try (var saved = new DrawState()) {
            var camera = event.getCamera().getPosition();
            var state = new RenderState();
            state.projection().set(RenderMatrices.toUmc(event.getProjectionMatrix()));
            state.model_view().set(RenderMatrices.toUmc(event.getModelViewMatrix()));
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
                    try {
                        RenderSystem.depthFunc(depth);
                        drawRail(binding, shader);
                        drawn++;
                    } finally {
                        RenderSystem.depthFunc(GL_LEQUAL);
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
}

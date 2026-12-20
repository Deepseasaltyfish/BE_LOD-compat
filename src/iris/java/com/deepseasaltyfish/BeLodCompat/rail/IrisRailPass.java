package com.deepseasaltyfish.BeLodCompat.rail;

import cam72cam.mod.ModCore;
import cam72cam.mod.render.GlobalRender;
import cam72cam.mod.render.opengl.RenderState;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.mojang.blaze3d.systems.RenderSystem;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiRenderPass;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderCleanupEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.api.v0.IrisApi;
import net.irisshaders.iris.compat.dh.DHCompatInternal;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;

import static org.lwjgl.opengl.GL32.*;

/** Iris cancels DH's vanilla composite. Submit before opaque cleanup, before the DH depth copy. */
final class IrisRailPass extends DhApiBeforeRenderCleanupEvent implements DistantRailDepth.ShaderTarget {
    private final DistantRailDepth owner;
    private int terrain, depth, draws;
    private boolean checked, compatible, disabled;
    private long nextLog;
    private String status, lastStatus, lastPack;
    private IrisTerrainTarget target;
    private ExtendedShader entity;

    IrisRailPass(DistantRailDepth owner) {
        this.owner = owner;
    }

    @Override public void beforeCleanup(DhApiEventParam<DhApiRenderParam> event) {
        var p = event.value;
        if (!ModConfigs.distantIrisModels) {
            disabled = false;
            nextLog = 0;
            return;
        }
        if (disabled || p == null || p.renderPass != EDhApiRenderPass.OPAQUE || !owner.canDrawIris()) return;
        try {
            var api = IrisApi.getInstance();
            if (!api.isShaderPackInUse() || api.isRenderingShadowPass()) return;
            var pipeline = Iris.getPipelineManager().getPipelineNullable();
            if (pipeline == null || pipeline.getDHCompat() == null
                    || !(pipeline.getDHCompat().getInstance() instanceof DHCompatInternal dh)
                    || !dh.shouldOverride || dh.getSolidFB() == null || dh.getSolidShader() == null) return;
            terrain = dh.getSolidFB().getId();
            depth = dh.getStoredDepthTex();
            if (terrain <= 0 || depth <= 0 || !(p.nearClipPlane > 0 && p.farClipPlane > p.nearClipPlane)) return;
            var camera = GlobalRender.getCameraPos(p.partialTicks);
            if (!owner.prepare(camera)) return;

            // Reproduce Iris LodRendererEvents' forward-Z camera, not DH's native reverse-Z projection.
            var captured = CapturedRenderingState.INSTANCE;
            var vanilla = captured.getGbufferProjection();
            var projection = new Matrix4f().setPerspective(vanilla.perspectiveFov(), vanilla.m11() / vanilla.m00(),
                    p.nearClipPlane, p.farClipPlane);
            var state = new RenderState();
            state.projection().set(RailBridge.matrix(projection));
            state.model_view().set(RailBridge.matrix(captured.getGbufferModelView()));
            state.translate(-camera.x, -camera.y, -camera.z);
            int oldDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int oldRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            draws = 0;
            checked = compatible = false;
            status = "no ready meshes";
            try (var saved = new DistantRailDepth.DrawState()) {
                // Iris only selects a pack shader while the main target is logically bound.
                // No geometry is submitted to it here or in bind().
                Minecraft.getInstance().getMainRenderTarget().bindWrite(false);
                if (GameRenderer.getRendertypeEntityCutoutShader() instanceof ExtendedShader shader
                        && shader.PROJECTION_MATRIX != null && shader.MODEL_VIEW_MATRIX != null) {
                    entity = shader;
                    owner.draw(state, camera, false, p.partialTicks, this);
                } else {
                    status = "no Iris entity projection";
                }
            } finally {
                try {
                    if (target != null) target.finish();
                } finally {
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldDraw);
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, oldRead);
                    entity = null;
                }
            }
            boolean debug = ModConfigs.distantRailDebug || ModConfigs.distantStockDebug;
            String pack = Iris.getCurrentPackName();
            if (!java.util.Objects.equals(pack, lastPack) || nextLog == 0
                    || ((debug || !status.equals(lastStatus)) && System.nanoTime() >= nextLog)) {
                lastPack = pack;
                lastStatus = status;
                nextLog = System.nanoTime() + 5_000_000_000L;
                ModCore.info("[IR-Distant] Iris pack=%s status=%s submissions=%d target=%d depth=%d near=%.2f far=%.2f",
                        pack, status, draws, terrain, depth, p.nearClipPlane, p.farClipPlane);
            }
        } catch (RuntimeException | LinkageError error) {
            disabled = true;
            ModCore.catching(error, "Iris rail pass disabled; toggle distantIrisModels to retry");
        }
    }

    @Override public boolean bind() {
        // VBO.bind has already applied the pack's entity shader and bound its normal G-buffer.
        // Check the actual textures, not pack names or framebuffer indices, once per frame.
        if (RenderSystem.getShader() != entity) {
            status = "unexpected UMC shader";
            return false;
        }
        if (!checked) {
            checked = true;
            if (target == null) target = new IrisTerrainTarget();
            compatible = target.select(terrain, depth);
            status = !compatible ? "incompatible entity/DH targets" : target.remapped() ? "ready-remapped" : "ready";
        } else if (compatible) {
            target.bind();
        }
        if (!compatible) return false;
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.depthFunc(GL_LEQUAL);
        draws++;
        return true;
    }
}

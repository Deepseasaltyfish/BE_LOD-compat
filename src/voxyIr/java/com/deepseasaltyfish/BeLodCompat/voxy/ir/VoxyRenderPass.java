package com.deepseasaltyfish.BeLodCompat.voxy.ir;

import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.opengl.RenderState;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.ir.rail.DistantRailRender;
import com.deepseasaltyfish.BeLodCompat.ir.render.DrawState;
import com.deepseasaltyfish.BeLodCompat.ir.render.RenderMatrices;
import com.deepseasaltyfish.BeLodCompat.ir.render.ShaderTarget;
import com.deepseasaltyfish.BeLodCompat.ir.stock.DistantStockRender;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import me.cortex.voxy.client.compat.LodPipelineHooks;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.NormalRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.util.IrisUtil;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;

import static org.lwjgl.opengl.GL33C.*;

/** Called after opaque terrain and before Neo Voxy restores vanilla's depth sentinel. */
final class VoxyRenderPass implements LodPipelineHooks.Renderer {
    private final DistantRailRender rails = new DistantRailRender();
    private final DistantStockRender stock;
    private final VoxyModelShader shader = new VoxyModelShader();
    private boolean railFailed, stockFailed, railsActive, stockActive;

    private VoxyRenderPass() {
        DistantStockRender vehicles = null;
        try {
            Class.forName("cam72cam.immersiverailroading.track.graph.VehicleData$Motion", false, getClass().getClassLoader());
            vehicles = new DistantStockRender();
        } catch (ClassNotFoundException | LinkageError error) {
            LogUtils.getLogger().warn("[IR-Stock] No vehicle motion data support; keeping tracks only", error);
        }
        stock = vehicles;
    }

    static void register() {
        var pass = new VoxyRenderPass();
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> pass.onResourceReload());
        LodPipelineHooks.register(pass);
        LogUtils.getLogger().info("[IR-Distant] Neo Voxy model renderer registered, vehicles={}", pass.stock != null);
    }

    @Override public void onResourceReload() {
        shader.reset();
        rails.clear();
        if (stock != null) stock.clear();
        railsActive = stockActive = railFailed = stockFailed = false;
    }

    @Override public void render(AbstractRenderPipeline pipeline, Viewport<?> view, int depthFunc) {
        var mc = Minecraft.getInstance();
        if (IrisUtil.irisShadowActive()) return;
        // Some active packs use Voxy's ordinary color pipeline rather than its Iris MRTs.
        boolean packActive = !(pipeline instanceof NormalRenderPipeline) || IrisUtil.irisShaderPackEnabled();
        if (mc.player == null || mc.level == null || ModCore.isInReload()
                || (packActive && !ModConfigs.distantIrisModels)) {
            if (railsActive || stockActive) onResourceReload();
            return;
        }
        var camera = new Vec3d(view.cameraX, view.cameraY, view.cameraZ);
        boolean tracks = false, vehicles = false;
        if (!ModConfigs.distantRailModels) {
            if (railsActive) rails.clear();
            railsActive = railFailed = false;
        } else if (!railFailed) {
            railsActive = true;
            try {
                tracks = rails.hasTracks();
            } catch (RuntimeException | LinkageError error) {
                disableRails(error);
            }
        }
        if (stock != null && !ModConfigs.distantStockModels) {
            if (stockActive) stock.clear();
            stockActive = stockFailed = false;
        } else if (stock != null && !stockFailed) {
            stockActive = true;
            try {
                stock.beginFrame();
                vehicles = stock.prepare(camera);
            } catch (RuntimeException | LinkageError error) {
                disableStock(error);
            }
        }
        if (!tracks && !vehicles) return;

        var state = new RenderState();
        state.projection().set(RenderMatrices.toUmc(view.projection));
        state.model_view().set(RenderMatrices.toUmc(view.modelView));
        state.translate(-camera.x, -camera.y, -camera.z);
        boolean reverse = depthFunc == GL_GEQUAL;
        int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4];
        glGetIntegerv(GL_VIEWPORT, viewport);
        float[] blendColor = new float[4];
        glGetFloatv(org.lwjgl.opengl.EXTBlendColor.GL_BLEND_COLOR_EXT, blendColor);
        float start = RenderSystem.getShaderFogStart(), end = RenderSystem.getShaderFogEnd();
        try (var saved = new DrawState()) {
            pipeline.setupAndBindOpaque(view);
            int target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            glViewport(0, 0, view.width, view.height);
            // The normal pipeline applies fog during composition. Do not also fade in UMC.
            RenderSystem.setShaderFogStart(1_000_000f);
            RenderSystem.setShaderFogEnd(1_000_001f);
            for (int unit = 0; unit < 3; unit++) glBindSampler(unit, 0);
            LodPipelineHooks.invalidateGlCaches();
            // Rails and rolling stock both need world-space shading and a real face index.
            ShaderTarget models;
            if (shader.prepare(pipeline, view)) {
                models = () -> {
                    if (!shader.bind(pipeline, view)) return false;
                    setupDepth(depthFunc);
                    return true;
                };
            } else {
                if (packActive) return;
                // UMC fallback only for the plain framebuffer. Encode up instead of opacity.
                glBlendColor(0, 0, 0, 1f / 255f);
                glBlendEquation(GL_FUNC_ADD);
                models = () -> {
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target);
                    glEnable(GL_BLEND);
                    glBlendFuncSeparate(GL_ONE, GL_ZERO, GL_CONSTANT_ALPHA, GL_ZERO);
                    setupDepth(depthFunc);
                    return true;
                };
            }
            if (tracks) {
                try {
                    rails.draw(state, camera, reverse, null, models);
                } catch (RuntimeException | LinkageError error) {
                    disableRails(error);
                }
            }
            if (vehicles) {
                try {
                    shader.beginStock();
                    stock.draw(state, camera, reverse, mc.getTimer().getGameTimeDeltaPartialTick(false), models);
                } catch (RuntimeException | LinkageError error) {
                    disableStock(error);
                }
            }
        } finally {
            // LodPipelineHooks restores the equations, factors, samplers and enable bits.
            glBlendColor(blendColor[0], blendColor[1], blendColor[2], blendColor[3]);
            glStencilFunc(GL_EQUAL, 1, 1);
            glStencilOp(GL_KEEP, GL_KEEP, GL_KEEP);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            RenderSystem.setShaderFogStart(start);
            RenderSystem.setShaderFogEnd(end);
        }
    }

    private static void setupDepth(int depthFunc) {
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(depthFunc);
        glDepthMask(true);
        // Same marker as section meshes. Only a passing depth test may claim a pixel.
        glEnable(GL_STENCIL_TEST);
        glStencilFunc(GL_ALWAYS, 3, 0xff);
        glStencilOp(GL_KEEP, GL_KEEP, GL_REPLACE);
    }

    private void disableRails(Throwable error) {
        railFailed = true;
        LogUtils.getLogger().warn("[IR-Distant] Neo Voxy rail rendering disabled until reload", error);
    }

    private void disableStock(Throwable error) {
        stockFailed = true;
        LogUtils.getLogger().warn("[IR-Stock] Neo Voxy vehicle rendering disabled until reload", error);
    }
}

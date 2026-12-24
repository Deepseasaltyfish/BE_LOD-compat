package com.deepseasaltyfish.BeLodCompat.dh.ir;

import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.GlobalRender;
import cam72cam.mod.render.ShaderHelper;
import cam72cam.mod.render.opengl.RenderState;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.ir.rail.DistantRailRender;
import com.deepseasaltyfish.BeLodCompat.ir.render.DrawState;
import com.deepseasaltyfish.BeLodCompat.ir.render.ShaderTarget;
import com.deepseasaltyfish.BeLodCompat.ir.stock.DistantStockRender;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiRenderPass;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeApplyShaderRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderCleanupEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix3f;
import org.lwjgl.opengl.GL;
import util.Matrix4;

import static org.lwjgl.opengl.GL32.*;

/** Optional DH 3.4 client integration. Own only the FBO, never clear or free DH's textures. */
final class DhRenderPass extends DhApiBeforeApplyShaderRenderEvent {
    private int framebuffer;
    private boolean disabled;
    private boolean logged;
    private boolean rendered;
    private final RailBridge bridge = new RailBridge(() -> IrIntegration.bridgeShader);
    private final DistantRailRender rails = new DistantRailRender();
    private final DistantStockRender stock = new DistantStockRender();
    private boolean stockDisabled;
    private boolean drawTracks, drawStock;

    static void register() {
        var instance = new DhRenderPass();
        var result = DhApiEventRegister.on(DhApiBeforeApplyShaderRenderEvent.class, instance);
        ModCore.info("[IR-Distant] DH before-apply API registered=%s %s", result.success, result.message);
        if (result.success) {
            NeoForge.EVENT_BUS.addListener(instance::beginFrame);
            NeoForge.EVENT_BUS.addListener(instance.bridge::afterTerrain);
            if (ModList.get().isLoaded("iris")) instance.registerIris();
        }
    }

    // Optional source set: LT-only and IR builds without the Iris development jar still work.
    private void registerIris() {
        try {
            var type = Class.forName(getClass().getPackageName() + ".IrisRenderPass")
                    .asSubclass(DhApiBeforeRenderCleanupEvent.class);
            var listener = type.getDeclaredConstructor(DhRenderPass.class).newInstance(this);
            var result = DhApiEventRegister.on(DhApiBeforeRenderCleanupEvent.class, listener);
            ModCore.info("[IR-Distant] Iris DH cleanup registered=%s %s", result.success, result.message);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            ModCore.info("[IR-Distant] Optional Iris adapter unavailable: %s", error.toString());
        }
    }

    private void beginFrame(RenderFrameEvent.Pre event) {
        rendered = false;
        bridge.beginFrame();
        boolean inactive = disabled || Minecraft.getInstance().level == null || ModCore.isInReload();
        if (inactive || !ModConfigs.distantRailModels) rails.clear();
        if (inactive || !ModConfigs.distantStockModels || stockDisabled) stock.clear();
        else stock.beginFrame();
        if (inactive || !ModConfigs.distantStockModels) stockDisabled = false;
        if (inactive || (!ModConfigs.distantRailModels && (!ModConfigs.distantStockModels || stockDisabled))) {
            if (framebuffer != 0) {
                glDeleteFramebuffers(framebuffer);
                framebuffer = 0;
            }
            logged = false;
        }
    }

    @Override public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
        if (disabled || rendered || (!ModConfigs.distantRailModels && !ModConfigs.distantStockModels) || !RenderSystem.isOnRenderThread()
                || Minecraft.getInstance().player == null || ModCore.isInReload() || event.isEventCanceled()) return;
        try {
            if (ShaderHelper.isShaderPackEnabled()) return;
            var p = event.value;
            if (p == null || p.renderPass == EDhApiRenderPass.TRANSPARENT) return;
            var camera = GlobalRender.getCameraPos(p.partialTicks);
            if (!prepare(camera)) return;
            var proxy = DhApi.Delayed.renderProxy;
            if (proxy == null) return;
            var color = proxy.getDhColorTextureGlId();
            var depth = proxy.getDhDepthTextureGlId();
            if (!color.success || !depth.success || color.payload == null || depth.payload == null
                    || !glIsTexture(color.payload) || !glIsTexture(depth.payload)) {
                return;
            }
            boolean reverse = proxy.getDepthDirection() == EDhApiDepthDirection.REVERSE_Z;
            boolean zero = proxy.getDepthRange() == EDhApiDepthRange.ZERO_TO_POS_ONE;
            boolean glZero = (GL.getCapabilities().OpenGL45 || GL.getCapabilities().GL_ARB_clip_control)
                    && glGetInteger(org.lwjgl.opengl.GL45.GL_CLIP_DEPTH_MODE) == org.lwjgl.opengl.GL45.GL_ZERO_TO_ONE;
            var raw = p.dhProjectionMatrix;
            boolean transpose = Math.abs(raw.m32 + 1) > 0.0001f;
            Matrix4 projection = matrix(raw, transpose);
            if (Math.abs(projection.m32 + 1) > 0.0001 || !Double.isFinite(projection.m23) || projection.m23 == 0) {
                return;
            }
            // Adapt the clip interval only if DH restored GL clip control before this event.
            if (zero != glZero) {
                double factor = zero ? 2 : 0.5;
                projection.m22 = projection.m22 * factor + (zero ? 1 : -0.5);
                projection.m23 *= factor;
            }
            var state = new RenderState();
            state.projection().set(projection);
            state.model_view().set(matrix(p.dhModelViewMatrix, transpose));
            state.translate(-camera.x, -camera.y, -camera.z);
            render(state, camera, color.payload, depth.payload, reverse, zero, glZero, p.partialTicks);
        } catch (RuntimeException | LinkageError error) {
            bridge.beginFrame();
            disabled = true;
            ModCore.info("[IR-Distant] DH pass disabled: %s", error.toString());
        }
    }

    boolean canDrawIris() {
        return !disabled && !rendered && ModConfigs.distantIrisModels
                && (ModConfigs.distantRailModels || ModConfigs.distantStockModels)
                && RenderSystem.isOnRenderThread() && Minecraft.getInstance().player != null && !ModCore.isInReload();
    }

    boolean prepare(Vec3d camera) {
        drawTracks = ModConfigs.distantRailModels && rails.hasTracks();
        drawStock = false;
        if (ModConfigs.distantStockModels && !stockDisabled) {
            try {
                drawStock = stock.prepare(camera);
            } catch (RuntimeException | LinkageError error) {
                disableStock(error);
            }
        }
        return drawTracks || drawStock;
    }

    void draw(RenderState state, Vec3d camera, boolean reverse, float partial, ShaderTarget target) {
        rendered = true;
        if (drawTracks) rails.draw(state, camera, reverse, bridge, target);
        if (drawStock) {
            try {
                stock.draw(state, camera, reverse, partial, target != null ? target : stockTarget(state));
            } catch (RuntimeException | LinkageError error) {
                disableStock(error);
            }
        }
    }

    // No shader pack: share the rail shader, removing the camera rotation from UMC's
    // per-car model-view matrix. Translation is irrelevant and gauge scale is uniform.
    private static ShaderTarget stockTarget(RenderState state) {
        var shader = IrIntegration.bridgeShader;
        if (shader == null) return null;
        var inverseView = new Matrix3f(state.model_view().copy().transpose().convertToMoj()).invert();
        var model = new Matrix3f();
        shader.safeGetUniform("BandSquared").set(0f, 0f);
        return new ShaderTarget() {
            @Override public boolean bind() {
                var viewModel = RenderSystem.getModelViewMatrix();
                shader.safeGetUniform("RollingStock").set(1);
                shader.safeGetUniform("ModelToWorld").set(model.set(viewModel).mulLocal(inverseView));
                shader.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, viewModel,
                        RenderSystem.getProjectionMatrix(), Minecraft.getInstance().getWindow());
                shader.apply();
                return true;
            }

            @Override public void unbind() {
                shader.clear();
                // The next draw may be the vanilla rail replay, with baked orientations.
                shader.safeGetUniform("RollingStock").set(0);
                shader.safeGetUniform("ModelToWorld").set(model.identity());
            }
        };
    }

    private void disableStock(Throwable error) {
        stockDisabled = true;
        ModCore.info("[IR-Stock] Vehicle rendering disabled for this session: %s", error.toString());
    }

    private static Matrix4 matrix(DhApiMat4f m, boolean transpose) {
        Matrix4 result = new Matrix4(m.m00,m.m01,m.m02,m.m03, m.m10,m.m11,m.m12,m.m13,
                m.m20,m.m21,m.m22,m.m23, m.m30,m.m31,m.m32,m.m33);
        return transpose ? result.transpose() : result;
    }

    private void render(RenderState state, Vec3d camera, int color, int depth,
                        boolean reverse, boolean zero, boolean glZero, float partial) {
        int oldFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4];
        glGetIntegerv(GL_VIEWPORT, viewport);
        var saved = new DrawState();
        try {
            if (framebuffer == 0) framebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depth, 0);
            if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                return;
            }
            int old = glGetInteger(GL_TEXTURE_BINDING_2D);
            glBindTexture(GL_TEXTURE_2D, color);
            int width = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH);
            int height = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT);
            glBindTexture(GL_TEXTURE_2D, old);
            glViewport(0, 0, width, height);
            if (!logged) {
                logged = true;
                var m = state.projection();
                ModCore.info("[IR-Distant] DH targets=%dx%d reverse=%s zero=%s glZero=%s projection=%.5f,%.5f",
                        width, height, reverse, zero, glZero, m.m22, m.m23);
            }
            draw(state, camera, reverse, partial, null);
        } finally {
            // Do not keep DH textures alive across resize or a renderer reset.
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 0, 0);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, 0, 0);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, oldFbo);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            saved.close();
        }
    }
}

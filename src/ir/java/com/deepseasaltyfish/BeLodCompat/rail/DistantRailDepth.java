package com.deepseasaltyfish.BeLodCompat.rail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.GlobalRender;
import cam72cam.mod.render.ShaderHelper;
import cam72cam.mod.render.opengl.RenderState;
import com.mojang.blaze3d.systems.RenderSystem;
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
import org.lwjgl.opengl.GL;
import util.Matrix4;

import static org.lwjgl.opengl.GL32.*;

/** Optional DH 3.4 client integration. Own only the FBO, never clear or free DH's textures. */
final class DistantRailDepth extends DhApiBeforeApplyShaderRenderEvent {
    private int framebuffer;
    private boolean disabled;
    private boolean logged;
    private boolean rendered;
    private final RailBridge bridge = new RailBridge();
    private final DistantRailRender renderer = new DistantRailRender();
    private final DistantStockRender stock = new DistantStockRender();
    private boolean stockDisabled;
    private boolean drawTracks, drawStock;

    static void register() {
        var instance = new DistantRailDepth();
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
            var type = Class.forName(getClass().getPackageName() + ".IrisRailPass")
                    .asSubclass(DhApiBeforeRenderCleanupEvent.class);
            var listener = type.getDeclaredConstructor(DistantRailDepth.class).newInstance(this);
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
        if (inactive || !ModConfigs.distantRailModels) renderer.clear();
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

    // UMC's bind applies an entity shader, which also binds the *vanilla* depth target
    // under Iris. Select the DH target only after bind, immediately before the draw.
    interface ShaderTarget {
        boolean bind();
    }

    boolean canDrawIris() {
        return !disabled && !rendered && ModConfigs.distantIrisModels
                && (ModConfigs.distantRailModels || ModConfigs.distantStockModels)
                && RenderSystem.isOnRenderThread() && Minecraft.getInstance().player != null && !ModCore.isInReload();
    }

    boolean prepare(Vec3d camera) {
        drawTracks = ModConfigs.distantRailModels && renderer.hasTracks();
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
        if (drawTracks) renderer.draw(state, camera, reverse, bridge, target);
        if (drawStock) {
            try {
                stock.draw(state, camera, reverse, partial, target);
            } catch (RuntimeException | LinkageError error) {
                disableStock(error);
            }
        }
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

    /** UMC's VBO binding changes GL state even when drawing into the vanilla target. */
    static final class DrawState implements AutoCloseable {
        private final int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING), oldBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        private final int oldProgram = glGetInteger(GL_CURRENT_PROGRAM), unit = glGetInteger(GL_ACTIVE_TEXTURE);
        private final int oldDepth = glGetInteger(GL_DEPTH_FUNC);
        private final boolean mask = glGetBoolean(GL_DEPTH_WRITEMASK), test = glIsEnabled(GL_DEPTH_TEST);
        private final boolean blend = glIsEnabled(GL_BLEND), cull = glIsEnabled(GL_CULL_FACE);
        private final int[] bindings = new int[8];
        private final int[] shaderTextures = new int[8];
        private final ShaderInstance shader = RenderSystem.getShader();

        DrawState() {
            for (int i = 0; i < bindings.length; i++) {
                shaderTextures[i] = RenderSystem.getShaderTexture(i);
                glActiveTexture(GL_TEXTURE0 + i);
                bindings[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
            }
            glActiveTexture(unit);
        }

        @Override public void close() {
            RenderSystem.setShader(() -> shader);
            RenderSystem.depthMask(mask);
            RenderSystem.depthFunc(oldDepth);
            if (test) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            if (blend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            glUseProgram(oldProgram);
            glBindVertexArray(oldVao);
            glBindBuffer(GL_ARRAY_BUFFER, oldBuffer);
            for (int i = 0; i < bindings.length; i++) {
                RenderSystem.setShaderTexture(i, shaderTextures[i]);
                RenderSystem.activeTexture(GL_TEXTURE0 + i);
                RenderSystem.bindTexture(bindings[i]);
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(GL_TEXTURE_2D, bindings[i]);
            }
            RenderSystem.activeTexture(unit);
            glActiveTexture(unit);
        }
    }
}
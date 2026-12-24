package com.deepseasaltyfish.BeLodCompat.voxy.ir;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import me.cortex.voxy.client.compat.create.DistantShaders;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.NormalRenderPipeline;
import me.cortex.voxy.client.core.gl.shader.Shader;
import me.cortex.voxy.client.core.gl.shader.ShaderLoader;
import me.cortex.voxy.client.core.gl.shader.ShaderType;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.util.LightMapHelper;
import org.joml.Matrix4f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.lwjgl.opengl.GL45C.*;

/** Adapt UMC's already bound entity VBO to Voxy's own opaque fragment contract. */
final class VoxyModelShader {
    private final Matrix4f inverseView = new Matrix4f(), model = new Matrix4f();
    private AbstractRenderPipeline owner;
    private Shader program;
    private boolean patched, switchToStock;
    private int submissions;

    void reset() {
        if (program != null) program.free();
        owner = null;
        program = null;
        submissions = 0;
    }

    private void compile(AbstractRenderPipeline pipeline) throws IOException {
        String vertex;
        try (var stream = getClass().getResourceAsStream("/assets/be_lod_compat/shaders/ir_voxy.vert")) {
            if (stream == null) throw new IOException("Missing IR Voxy vertex shader");
            vertex = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String taa = pipeline.taaFunction("irTaaShift");
        vertex += "\n" + (taa == null ? "vec2 irTaaShift() { return vec2(0.0); }" : taa);
        String plain = ShaderLoader.parse("voxy:compat/distant.frag");
        String fragment = pipeline.patchOpaqueShader(null, plain);
        patched = fragment != null;
        if (!patched && !(pipeline instanceof NormalRenderPipeline)) {
            throw new IOException("No opaque output for " + pipeline.getClass().getSimpleName());
        }
        program = Shader.make().defineIf("PATCHED_SHADER", patched)
                .addSource(ShaderType.VERTEX, vertex)
                .addSource(ShaderType.FRAGMENT, patched ? fragment : plain)
                .compile().name("be_lod_ir_voxy");
        LogUtils.getLogger().info("[IR-Distant] IR shader ready: pipeline={}, packOutput={}, taa={}",
                pipeline.getClass().getSimpleName(), patched, taa != null);
    }

    boolean prepare(AbstractRenderPipeline pipeline, Viewport<?> view) {
        // Cache failures only for this pipeline. Never send plain RGBA to arbitrary MRTs.
        if (owner != pipeline) {
            reset();
            owner = pipeline;
            try {
                compile(pipeline);
            } catch (IOException | RuntimeException | LinkageError error) {
                LogUtils.getLogger().warn("[IR-Distant] IR shader unavailable for {} until reload",
                        pipeline.getClass().getSimpleName(), error);
            }
        }
        if (program == null) return false;
        inverseView.set(view.modelView).invert();
        program.bind();
        DistantShaders.uploadMatrixAt(0, view.MVP);
        switchToStock = false;
        if (!patched) glUniform1i(8, 0);
        return true;
    }

    void beginStock() {
        switchToStock = !patched;
    }

    boolean bind(AbstractRenderPipeline pipeline, Viewport<?> view) {
        // UMC's entity shader can change the framebuffer, viewport and resource bindings.
        // Restore the pack's own buffers after each bind, not just once before the loop.
        int texture = RenderSystem.getShaderTexture(0);
        if (texture == 0) return false;
        pipeline.setupAndBindOpaque(view);
        glViewport(0, 0, view.width, view.height);
        program.bind();
        if (switchToStock) {
            glUniform1i(8, 1);
            switchToStock = false;
        }
        // RenderContext.apply installs view * camera-relative model until the binding closes.
        DistantShaders.uploadMatrixAt(4, model.set(inverseView).mul(RenderSystem.getModelViewMatrix()));
        glBindTextureUnit(0, texture);
        glBindSampler(0, 0);
        if (!patched) LightMapHelper.bind(1);
        glDisable(GL_BLEND);
        glDisable(GL_CULL_FACE);
        if (submissions++ == 0) LogUtils.getLogger().info("[IR-Distant] First IR shader submission: {}x{}", view.width, view.height);
        return true;
    }
}

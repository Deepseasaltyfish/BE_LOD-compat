package com.deepseasaltyfish.BeLodCompat.ir.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.ShaderInstance;

import static org.lwjgl.opengl.GL32.*;

/** UMC's VBO binding changes GL state even when drawing into the vanilla target. */
public final class DrawState implements AutoCloseable {
    private final int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING), oldBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
    private final int oldProgram = glGetInteger(GL_CURRENT_PROGRAM), unit = glGetInteger(GL_ACTIVE_TEXTURE);
    private final int oldDepth = glGetInteger(GL_DEPTH_FUNC);
    private final boolean mask = glGetBoolean(GL_DEPTH_WRITEMASK), test = glIsEnabled(GL_DEPTH_TEST);
    private final boolean blend = glIsEnabled(GL_BLEND), cull = glIsEnabled(GL_CULL_FACE);
    private final int[] bindings = new int[8];
    private final int[] shaderTextures = new int[8];
    private final ShaderInstance shader = RenderSystem.getShader();

    public DrawState() {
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

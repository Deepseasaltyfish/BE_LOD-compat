package com.deepseasaltyfish.BeLodCompat.ir.dh;

import static org.lwjgl.opengl.GL32.*;

/** Borrow only a compatible Iris target; never attach, clear or delete pack-owned textures. */
final class IrisTerrainTarget {
    private final int[] colors = new int[glGetInteger(GL_MAX_DRAW_BUFFERS)];

    // Called with the entity program's framebuffer bound. Leave it untouched on rejection.
    boolean select(int terrain, int depth) {
        int entity = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        if (entity == 0 || terrain <= 0 || depth <= 0 || !glIsFramebuffer(terrain)) return false;
        for (int i = 0; i < colors.length; i++) colors[i] = output(i);
        if (colors[0] <= 0) return false;
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, terrain);
        boolean match = attachment(GL_DEPTH_ATTACHMENT) == depth
                && glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
        // Check every enabled output, including optional normal/specular buffers, not just albedo.
        for (int i = 0; match && i < colors.length; i++) {
            int color = output(i);
            if (color != 0 && (color < 0 || color != colors[i])) match = false;
            if (i == 0 && color == 0) match = false;
        }
        if (!match) glBindFramebuffer(GL_DRAW_FRAMEBUFFER, entity);
        return match;
    }

    private static int output(int index) {
        int buffer = glGetInteger(GL_DRAW_BUFFER0 + index);
        return buffer == GL_NONE ? 0 : attachment(buffer);
    }

    private static int attachment(int slot) {
        return glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, slot, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL_TEXTURE
                ? glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, slot, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) : -1;
    }
}

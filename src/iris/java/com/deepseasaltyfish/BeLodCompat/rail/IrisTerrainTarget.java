package com.deepseasaltyfish.BeLodCompat.rail;

import static org.lwjgl.opengl.GL32.*;

/** Use the pack's DH target directly, or route only shared textures in entity output order. */
final class IrisTerrainTarget {
    private final int[] colors = new int[glGetInteger(GL_MAX_DRAW_BUFFERS)];
    private final int[] routes = new int[colors.length];
    private int scratch, selected;

    // Called with the entity program's framebuffer bound. Leave it untouched on rejection.
    boolean select(int terrain, int depth) {
        int entity = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        if (entity == 0 || terrain <= 0 || depth <= 0 || !glIsFramebuffer(terrain)) return false;
        for (int i = 0; i < colors.length; i++) colors[i] = output(i);
        if (colors[0] <= 0) return false;
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, terrain);
        if (attachment(GL_DEPTH_ATTACHMENT) == depth && complete() && output(0) == colors[0]) {
            boolean direct = true;
            for (int i = 1; i < colors.length; i++) {
                int color = output(i);
                if (color == 0) continue;
                if (color < 0 || color != colors[i]) {
                    direct = false;
                    break;
                }
            }
            if (direct) {
                selected = terrain;
                return true;
            }
            if (routeShared(depth)) return true;
        }
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, entity);
        return false;
    }

    private boolean routeShared(int depth) {
        // E.g. entity [albedo, material, normal] vs DH [albedo, mask, material].
        // Require actual evidence of reordering, not just two unrelated targets with shared albedo.
        java.util.Arrays.fill(routes, GL_NONE);
        routes[0] = GL_COLOR_ATTACHMENT0;
        boolean reordered = false;
        for (int i = 1; i < colors.length; i++) {
            int texture = output(i);
            if (texture < 0) return false;
            if (texture == 0) continue;
            for (int j = 1; j < colors.length; j++) {
                if (texture != colors[j]) continue;
                routes[j] = GL_COLOR_ATTACHMENT0 + j;
                reordered |= i != j;
                break;
            }
        }
        if (!reordered) return false;

        // Don't mutate Iris's draw buffers. Only borrow attachments for this opaque pass.
        if (scratch == 0) scratch = glGenFramebuffers();
        selected = scratch;
        bind();
        attach(depth);
        glDrawBuffers(routes);
        return complete();
    }

    private void attach(int depth) {
        glFramebufferTexture(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, depth, 0);
        for (int i = 0; i < routes.length; i++) {
            if (routes[i] != GL_NONE) glFramebufferTexture(GL_DRAW_FRAMEBUFFER, routes[i], depth == 0 ? 0 : colors[i], 0);
        }
    }

    boolean remapped() { return selected != 0 && selected == scratch; }

    void bind() { glBindFramebuffer(GL_DRAW_FRAMEBUFFER, selected); }

    // Never retain Iris textures across resize, pack switch or world unload. Caller restores FBOs.
    void finish() {
        if (remapped()) {
            bind();
            attach(0);
        }
        selected = 0;
    }

    private static boolean complete() {
        return glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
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

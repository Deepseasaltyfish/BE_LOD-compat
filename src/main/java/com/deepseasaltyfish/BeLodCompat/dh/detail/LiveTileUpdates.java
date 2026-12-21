package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.LiveTileReader;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.LinkedHashSet;

/** Only committed edits without packet data need live LT access. Entirely client-thread confined. */
public final class LiveTileUpdates {
    private static final LinkedHashSet<BlockPos> PENDING = new LinkedHashSet<>();
    private static ClientLevel current;
    private static LiveTileReader access;
    private static boolean incompatible;

    public static void changed(BlockEntity be) {
        Minecraft mc = Minecraft.getInstance();
        if (incompatible || !mc.isSameThread() || mc.level == null || be.getLevel() != mc.level) return;
        checkLevel(mc.level);
        if (PENDING.size() < 8192) PENDING.add(be.getBlockPos().immutable());
    }

    public static void received(BlockPos pos) {
        if (Minecraft.getInstance().isSameThread()) PENDING.remove(pos);
    }

    private static void checkLevel(ClientLevel level) {
        if (level != current) {
            PENDING.clear();
            current = level;
        }
    }

    static void flush() {
        ClientLevel level = Minecraft.getInstance().level;
        checkLevel(level);
        if (level == null || PENDING.isEmpty()) return;
        DetailStore store = DetailStore.forLevel(level.dimension().location().toString());
        for (int i = 0; i < 128 && !PENDING.isEmpty(); i++) {
            BlockPos pos = PENDING.removeFirst();
            if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            BlockEntity be = level.getBlockEntity(pos);
            if (be == null || be.isRemoved()) continue;
            try {
                if (access == null) access = new LiveTileReader();
                if (access.accepts(be)) store.publish(pos, access.copy(be));
            } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
                incompatible = true;
                PENDING.clear();
                LogUtils.getLogger().warn("Incompatible LittleTiles edit API; retaining packet-based snapshots", e);
                return;
            }
        }
    }
}

package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Material;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.TileBuilder;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;

/** Only committed edits without packet data need live LT access. Entirely client-thread confined. */
public final class LiveTileUpdates {
    private static final LinkedHashSet<BlockPos> PENDING = new LinkedHashSet<>();
    private static ClientLevel current;
    private static Access access;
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
                if (access == null) access = new Access();
                if (access.tiles.isInstance(be)) access.copy(be, store);
            } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
                incompatible = true;
                PENDING.clear();
                LogUtils.getLogger().warn("Incompatible LittleTiles edit API; retaining packet-based snapshots", e);
                return;
            }
        }
    }

    // LT is optional. Resolve its public data once, never serialize the BE or recalculate its face cache.
    private static final class Access {
        private static final String LT = "team.creative.littletiles.common.";
        final Class<?> tiles = Class.forName(LT + "block.entity.BETiles");
        final Method grid = tiles.getMethod("getGrid"), all = tiles.getMethod("allTiles");
        final Field count = grid.getReturnType().getField("count");
        final Field value = Class.forName("team.creative.creativecore.common.util.type.list.Pair").getField("value");
        final Class<?> tile = Class.forName(LT + "block.little.tile.LittleTile");
        final Field color = tile.getField("color");
        final Method name = tile.getMethod("getBlockName");
        final Class<?> box = Class.forName(LT + "math.box.LittleBox");
        final Method array = box.getMethod("getArray");
        final Field x = box.getField("minX"), y = box.getField("minY"), z = box.getField("minZ");
        final Field ex = box.getField("maxX"), ey = box.getField("maxY"), ez = box.getField("maxZ");

        Access() throws ReflectiveOperationException {}

        void copy(BlockEntity be, DetailStore store) throws ReflectiveOperationException {
            int size = count.getInt(grid.invoke(be));
            if (size < 1 || size > 65536) return;
            TileBuilder result = new TileBuilder(size);
            outer: for (Object pair : (Iterable<?>)all.invoke(be)) {
                if (!result.consume()) break;
                Object part = value.get(pair);
                Material material = new Material((String)name.invoke(part), color.getInt(part));
                for (Object b : (Iterable<?>)part) {
                    if (!result.consume()) break outer;
                    if (b.getClass() != box) {
                        result.addArray(material, (int[])array.invoke(b), 0);
                        continue;
                    }
                    result.add(material, x.getInt(b), y.getInt(b), z.getInt(b), ex.getInt(b), ey.getInt(b), ez.getInt(b));
                }
            }
            store.publish(be.getBlockPos(), result.build());
        }
    }
}

package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.seibel.distanthorizons.api.interfaces.block.IDhApiBiomeWrapper;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.world.level.FoliageColor;
import net.minecraft.world.level.biome.Biome;

/** Per-build RGB only. Never keep the source, level, biome holder or a pooled DH event. */
public final class DetailFoliage implements AutoCloseable {
    private static final ThreadLocal<DetailFoliage> ACTIVE = new ThreadLocal<>();
    private final DetailFoliage previous;
    private final int sectionX, sectionZ;
    private Int2IntOpenHashMap tops;

    private DetailFoliage(long pos) {
        previous = ACTIVE.get();
        sectionX = DhSectionPos.getX(pos);
        sectionZ = DhSectionPos.getZ(pos);
    }

    public static DetailFoliage begin(long pos) {
        var build = new DetailFoliage(pos);
        ACTIVE.set(build);
        return build;
    }

    @Override public void close() {
        if (previous == null) ACTIVE.remove();
        else ACTIVE.set(previous);
    }

    static int biomeColor(IDhApiBiomeWrapper wrapper) {
        Object value = wrapper == null ? null : wrapper.getWrappedMcObject();
        if (value instanceof Holder<?> holder && holder.isBound()) value = holder.value();
        return value instanceof Biome biome ? 0xff000000 | biome.getFoliageColor() : FoliageColor.getDefaultColor();
    }

    // DH supplies the inclusive top of each full-data run, even when the LT
    // representative is a log or its snapshot hasn't arrived yet.
    static void record(int x, int y, int z, int foliage) {
        var build = ACTIVE.get();
        if (build == null || x >> 6 != build.sectionX || z >> 6 != build.sectionZ) return;
        if (build.tops == null) build.tops = new Int2IntOpenHashMap();
        build.tops.put(key(x, y, z), foliage | 0xff000000);
    }

    private static int key(int x, int y, int z) { return y << 12 | (z & 63) << 6 | (x & 63); }

    static int at(int x, int y, int z, int top) {
        var build = ACTIVE.get();
        if (build != null && build.tops != null && x >> 6 == build.sectionX && z >> 6 == build.sectionZ) {
            // More than one biome run can collapse into the same render run. Never
            // search beyond this holder or borrow a different column's color.
            for (int above = y; above <= top; above++) {
                int tint = build.tops.get(key(x, above, z));
                if (tint == 0) continue;
                // A tall LT holder should cost one pass, not one scan per Y.
                for (int fill = y; fill < above; fill++) build.tops.put(key(x, fill, z), tint);
                return tint;
            }
        }
        return FoliageColor.getDefaultColor();
    }
}

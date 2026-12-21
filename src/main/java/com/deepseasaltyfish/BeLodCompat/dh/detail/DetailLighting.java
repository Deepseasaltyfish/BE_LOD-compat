package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Tiles;
import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.AdjacentColumnSets;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import it.unimi.dsi.fastutil.longs.LongArrayList;

/** Repair black model columns locally. A wrapper is shared by solid walls and open window frames. */
public final class DetailLighting {
    private static boolean holder(IBlockStateWrapper state) {
        return state != null && state.allowApiModelOverride() && BlockDataUtil.isLtState(state.getSerialString());
    }

    // Eight by eight parallel rays, conservatively blocking every subcell touched by a box.
    // Treat tilted faces as their bounds. Stack masks so offset holes don't transmit direct sky.
    static long openings(Tiles tiles, int axis) {
        if (tiles == null) return 0;
        long open = -1L;
        int u = (axis + 1) % 3, v = (axis + 2) % 3;
        for (var box : tiles.boxes()) {
            if ((box.material().argb() >>> 24) < 128) continue;
            int from = box.min(u) >> 5, to = (box.max(u) + 31) >> 5;
            int row = (1 << to) - (1 << from);
            for (int j = box.min(v) >> 5; j <= (box.max(v) - 1) >> 5; j++) open &= ~((long)row << (8 * j));
            if (open == 0) break;
        }
        return open;
    }

    static int transmitted(int sky, long open, int depth) {
        if (open == 0 || sky == 0) return 0;
        return Math.max(0, sky - depth - (64 - Long.bitCount(open)) / 12);
    }

    // Trace a short vertical path through LT and intervening air. Never invent light, change
    // ordinary columns, or write back to DH. Its source stores top light for each merged run.
    public static int throughTiles(IClientLevelWrapper level, FullDataSourceV2 source, int x, int z,
                                   LongArrayList column, int index) {
        if (source.getDataDetailLevel() != 0) return 0;
        long current = column.getLong(index);
        int expectedY = FullDataPointUtil.getBottomY(current) + FullDataPointUtil.getHeight(current);
        long open = -1L;
        int depth = 0;
        DetailStore store = null;
        for (int i = index - 1; i >= 0 && i >= index - 6; i--) {
            long above = column.getLong(i);
            int bottom = FullDataPointUtil.getBottomY(above), height = FullDataPointUtil.getHeight(above);
            if (bottom != expectedY || height <= 0) return 0;
            expectedY += height;
            IBlockStateWrapper state;
            try {
                state = source.mapping.getBlockStateWrapper(FullDataPointUtil.getId(above));
            } catch (IndexOutOfBoundsException invalid) {
                return 0; // leave corrupt column handling to DH
            }
            if (state == null) return 0;
            if (state.isAir()) continue;
            depth += height;
            if (depth >= 15 || !holder(state) || !level.hasSkyLight()) return 0;
            if (store == null) store = DetailStore.forLevel(level.getDimensionName());
            for (int y = 0; y < height; y++) {
                open &= openings(store.peekTiles(x, level.getMinHeight() + bottom + y, z), 1);
                if (open == 0) return 0;
            }
            int sky = FullDataPointUtil.getSkyLight(above);
            if (sky > 0) return transmitted(sky, open, depth);
        }
        return 0;
    }

    // Unlike the holder's single sky byte, the four adjacent render columns have per-height light.
    // No light from unknown columns, opaque walls, or the top of a slab above the current block.
    static byte sideSky(DetailStore store, int x, int y, int z, int localY,
                        ColumnRenderView[] adjacent, AdjacentColumnSets sets) {
        int best = 0;
        for (var dir : EDhDirection.CARDINAL_COMPASS) {
            ColumnRenderView view = adjacent[dir.compassIndex];
            if (view == null) continue;
            for (int i = 0; i < view.size; i++) {
                long point = view.get(i);
                if (!RenderDataPointUtil.doesDataPointExist(point)) break;
                if (RenderDataPointUtil.getYMin(point) > localY) continue;
                int light = RenderDataPointUtil.getLightSky(point);
                if (light <= best + 1) break;
                if (RenderDataPointUtil.getYMax(point) <= localY) {
                    best = light - 1; // air gap above the adjacent surface
                } else {
                    var set = sets.getDataPointRenderSet(dir, i);
                    if (set != null && holder(set.blockState)) {
                        int dx = dir.normal.x, dz = dir.normal.z;
                        long open = openings(store.peekTiles(x + dx, y, z + dz), dx == 0 ? 2 : 0);
                        best = Math.max(best, transmitted(light, open, 1));
                    }
                }
                break;
            }
        }
        return (byte)best;
    }
}
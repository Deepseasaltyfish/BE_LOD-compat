package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Material;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.TileBuilder;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Client thread only. Copy live geometry without serializing the BE or rebuilding LT face caches. */
public final class LiveTileReader {
    private static final String LT = "team.creative.littletiles.common.";
    private final Class<?> tiles = Class.forName(LT + "block.entity.BETiles");
    private final Method loaded = tiles.getMethod("hasLoaded");
    private final Method grid = tiles.getMethod("getGrid"), all = tiles.getMethod("allTiles");
    private final Field count = grid.getReturnType().getField("count");
    private final Field value = Class.forName("team.creative.creativecore.common.util.type.list.Pair").getField("value");
    private final Class<?> tile = Class.forName(LT + "block.little.tile.LittleTile");
    private final Field color = tile.getField("color");
    private final Method name = tile.getMethod("getBlockName");
    private final Class<?> box = Class.forName(LT + "math.box.LittleBox");
    private final Method array = box.getMethod("getArray");
    private final Field x = box.getField("minX"), y = box.getField("minY"), z = box.getField("minZ");
    private final Field ex = box.getField("maxX"), ey = box.getField("maxY"), ez = box.getField("maxZ");

    public LiveTileReader() throws ReflectiveOperationException {}

    public boolean accepts(BlockEntity be) { return tiles.isInstance(be); }

    public DetailSnapshot.Tiles copy(BlockEntity be) throws ReflectiveOperationException {
        if (!(boolean)loaded.invoke(be)) return null;
        int size = count.getInt(grid.invoke(be));
        if (size < 1 || size > 65536) return null;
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
        return result.build();
    }
}

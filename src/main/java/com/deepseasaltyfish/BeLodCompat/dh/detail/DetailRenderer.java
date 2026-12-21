package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.ClippedMesh;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.seibel.distanthorizons.core.config.Config.Client.Advanced.Graphics.Quality;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.AdjacentColumnSets;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.dataObjects.render.textures.DhBlockModelQuad;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import com.seibel.distanthorizons.coreapi.util.ColorUtil;
import net.minecraft.core.BlockPos;

import java.util.List;

/** Not a second renderer: submit individual faces into DH's existing opaque/transparent buffers. */
public final class DetailRenderer {
    private static final Box FULL = Box.of(0, 0, 0, 256, 256, 256, null);
    private static final DhBlockModelQuad[] CUBE = new DhBlockModelQuad[6];
    static {
        for (BoxFace face : BoxFace.ALL) CUBE[face.ordinal()] = face.quad(FULL);
    }

    public static boolean draw(LodQuadBuilder builder, IClientLevelWrapper level, BlockRenderSet set,
                               boolean textures, boolean normalColors, short x, short y, short z, short height,
                               int worldX, int worldZ, int color, byte materialId, byte sky, byte light,
                               ColumnRenderView[] adjacent, AdjacentColumnSets adjacentSets) {
        if (set.modelQuads.length != 1 || !set.blockState.allowApiModelOverride()) return false;
        int marker = set.modelQuads[0].cornerPositions[1];
        boolean lt = marker == DetailModelEvent.LT_HEIGHT;
        String serial = set.blockState.getSerialString();
        if (lt ? !BlockDataUtil.isLtState(serial) : marker != DetailModelEvent.IR_HEIGHT || !BlockDataUtil.isIrState(serial)) return false;

        drawRun(builder, level, lt, textures, normalColors, x, y, z, height, worldX, worldZ, color, materialId, sky, light,
                Quality.saturationMultiplier.get(), Quality.brightnessMultiplier.get(), DetailMaterials::resolve, adjacent, adjacentSets);
        return true;
    }

    public static short[] boxTextures(short[] original, String serial, IClientLevelWrapper level, long section,
                                      int detail, int relX, int relZ, long data) {
        return boxTextures(original, serial, level, section, detail, relX, relZ, data, DetailMaterials::resolve);
    }

    static short[] boxTextures(short[] original, String serial, IClientLevelWrapper level, long section,
                               int detail, int relX, int relZ, long data, Surfaces surfaces) {
        boolean lt = BlockDataUtil.isLtState(serial);
        if (!lt && !BlockDataUtil.isIrState(serial)) return original;
        if (lt && ModConfigs.Session.debug() == ModConfigs.DebugMode.ALL) return null;
        int x = DhSectionPos.getMinCornerBlockX(section) + (relX << detail);
        int z = DhSectionPos.getMinCornerBlockZ(section) + (relZ << detail);
        int y = level.getMinHeight() + RenderDataPointUtil.getYMax(data) - 1;
        String dimension = level.getDimensionName();
        DetailStore store = DetailStore.forLevel(dimension);
        Material material = store.representative(lt, x, y, z, detail);
        store.reportBox(lt, detail, material, dimension, x, y, z);
        // A null face array is DH's untextured path. Never draw the holder's missing sprite.
        return material == null ? null : surfaces.resolve(material, level, true).tileIds();
    }

    @FunctionalInterface
    interface Surfaces {
        DetailMaterials.Surface resolve(Material material, IClientLevelWrapper level, boolean textures);
    }

    static void drawRun(LodQuadBuilder builder, IClientLevelWrapper level, boolean lt, boolean textures, boolean normalColors,
                        short x, short y, short z, short height, int worldX, int worldZ, int color, byte materialId,
                        byte sky, byte light, float saturation, float brightness, Surfaces surfaces,
                        ColumnRenderView[] adjacent, AdjacentColumnSets adjacentSets) {
        String dimension = level.getDimensionName();
        DetailStore store = DetailStore.forLevel(dimension);
        // Consecutive boxes often share a state, even if every one has a different paint.
        var debug = ModConfigs.Session.debug();
        boolean shell = lt && store.coarseLt(worldX, worldZ);
        boolean diagnose = lt && normalColors && debug == ModConfigs.DebugMode.ALL;
        DetailMaterials.Surface surface = null;
        String lastState = null;
        int runTop = level.getMinHeight() + y + height - 1;
        for (int i = 0; i < height; i++) {
            short localY = (short)(y + i);
            int worldY = level.getMinHeight() + localY;
            int foliage = 0;
            // Distant LT uses only the material index. Do not promote geometry, scan a save or
            // count a successful shell as a missing model. IR is never subject to this cutoff.
            DetailSnapshot data = shell ? null : store.model(worldX, worldY, worldZ);
            if (!shell) store.report(lt, data, dimension, worldX, worldY, worldZ);
            List<Box> boxes;
            Material representative;
            if (lt && data instanceof Tiles tiles) {
                boxes = tiles.boxes();
                representative = tiles.representative();
            } else if (!lt && data instanceof Rail rail) {
                representative = store.bed(rail, worldX, worldZ);
                if (representative == null) continue;
                boxes = List.of(Box.of(0, rail.bottom(), 0, 256, rail.top(), 256, representative));
            } else {
                // Both a distance shell and an unresolved cell use a cube, never the LT holder sprite.
                Material coarse = shell ? store.representative(true, worldX, worldY, worldZ, 0) : null;
                long key = BlockPos.asLong(worldX, worldY, worldZ);
                boolean stats = lt && coarse == null && (debug != ModConfigs.DebugMode.OFF || ModConfigs.debugLogging);
                boolean pending = stats && store.reading(key);
                boolean highlight = pending && normalColors && debug != ModConfigs.DebugMode.OFF;
                Material preview = lt && normalColors && !diagnose && !highlight
                        ? (shell ? coarse : store.preview(key)) : null;
                if (stats && !shell) store.reportMiss(pending, preview != null);
                if (preview != null && !preview.state().equals(lastState)) {
                    surface = surfaces.resolve(preview, level, textures);
                    lastState = preview.state();
                }
                if (preview != null && preview.argb() == -1 && surface.leaf() == DetailMaterials.LeafTint.BIOME)
                    foliage = DetailFoliage.at(worldX, worldY, worldZ, runTop);
                int fallback = highlight ? 0xffc040ff : !diagnose ? color : coarse != null ? 0xff408aff : 0xffff3020;
                byte cubeSky = sky;
                if (shell && sky == 0 && ModConfigs.Session.SKYLIGHT && adjacent != null && level.hasSkyLight())
                    cubeSky = DetailLighting.sideSky(store, worldX, worldY, worldZ, localY, adjacent, adjacentSets);
                for (BoxFace face : BoxFace.ALL) {
                    int index = face.direction.faceIndex;
                    int argb = preview == null ? fallback : materialColor(surface, index, true, preview, preview,
                            height, color, foliage, saturation, brightness);
                    short tile = preview == null ? 0 : surface.tileIds()[index];
                    builder.addModelQuad(CUBE[face.ordinal()], x, localY, z, 0, 0, 0,
                            ColorUtil.applyShade(argb, level.getShade(face.direction)), tile,
                            preview == null ? materialId : surface.id(), cubeSky, light, false);
                }
                continue;
            }
            byte cellSky = sky;
            if (lt && sky == 0 && ModConfigs.Session.SKYLIGHT && adjacent != null && level.hasSkyLight()) {
                cellSky = DetailLighting.sideSky(store, worldX, worldY, worldZ, localY, adjacent, adjacentSets);
            }
            for (Box box : boxes) {
                Material material = box.material();
                if (!material.state().equals(lastState)) {
                    surface = surfaces.resolve(material, level, textures);
                    lastState = material.state();
                }
                if (foliage == 0 && material.argb() == -1 && surface.leaf() == DetailMaterials.LeafTint.BIOME)
                    foliage = DetailFoliage.at(worldX, worldY, worldZ, runTop);
                for (BoxFace face : BoxFace.ALL) {
                    if (face.covered(box, boxes)) continue;
                    Box visible = !lt && face.axis != 1 ? exposedBed(store, worldX, worldY, worldZ, box, face) : box;
                    if (visible == null) continue;
                    int index = face.direction.faceIndex;
                    int argb = color;
                    if (diagnose) {
                        argb = ((Tiles)data).approximate() ? 0xffffae00 : 0xff25ef78;
                    } else if (normalColors) {
                        argb = materialColor(surface, index, lt, material, representative, height, color, foliage, saturation, brightness);
                    }
                    short tile = diagnose ? 0 : surface.tileIds()[index];
                    boolean tilted = visible.tilt() != null;
                    ClippedMesh mesh = tilted ? visible.tilt().mesh() : null;
                    int end = mesh != null ? mesh.end(face.ordinal()) : tilted ? 2 : 1;
                    for (int part = mesh == null ? 0 : mesh.start(face.ordinal()); part < end; part++) {
                        DhBlockModelQuad quad = !tilted && visible.bounds() == FULL.bounds()
                                ? CUBE[face.ordinal()] : face.quad(visible, part);
                        if (quad == null) continue;
                        builder.addModelQuad(quad, x, localY, z, 0, 0, 0, ColorUtil.applyShade(argb, level.getShade(quad.shadeDirection)),
                                tile, surface.id(), cellSky, light, false);
                    }
                }
            }
        }
    }

    private static int materialColor(DetailMaterials.Surface surface, int index, boolean lt, Material material, Material representative,
                                     int height, int color, int foliage, float saturation, float brightness) {
        // Leaf faces use their own texture and unshaded tint, not the holder's final
        // (possibly unrelated, already shaded or missing) representative color.
        if (surface.leaf() == DetailMaterials.LeafTint.NONE && height == 1 && color != DetailMaterials.MISSING
                && material.argb() == -1 && material.equals(representative)
                && (surface.tintMask() & (1 << index)) != 0 && (!lt || (surface.base()[index] >>> 24) == 255)) return color;
        int argb = surface.color(index, material.argb(), foliage);
        if (!lt) argb = (argb & 0x00ffffff) | (material.argb() & 0xff000000);
        if (saturation == 1 && brightness == 1) return argb;
        float[] hsv = ColorUtil.argbToAhsv(argb);
        return ColorUtil.ahsvToArgb(hsv[0], hsv[1], hsv[2] * saturation, hsv[3] * brightness);
    }

    private static Box exposedBed(DetailStore store, int x, int y, int z, Box box, BoxFace face) {
        int step = face.positive ? 1 : -1;
        if (face.axis == 0) x += step; else z += step;
        Rail other = store.peekRail(x, y, z);
        if (other == null || !store.occludesBed(other)) return box;
        int bottom = box.min(1), top = box.max(1);
        if (other.bottom() <= bottom) bottom = Math.max(bottom, other.top());
        else if (other.top() >= top) top = Math.min(top, other.bottom());
        if (top <= bottom) return null;
        return Box.of(0, bottom, 0, 256, top, 256, box.material());
    }
}

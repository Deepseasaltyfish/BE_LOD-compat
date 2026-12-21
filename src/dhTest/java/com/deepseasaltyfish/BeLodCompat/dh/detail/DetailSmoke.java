package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;
import com.deepseasaltyfish.BeLodCompat.detail.Tilt;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailMaterials.LeafTint;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockModelOverrideEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.AdjacentColumnSets;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.BufferQuad;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnModel;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnRenderBufferBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockFaceTexture;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.dataObjects.transformers.FullDataToRenderDataTransformer;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.FoliageColor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** No game, assets or world necessary. Uses real DH quads and builder; substitutes the level and atlas. */
public final class DetailSmoke {
    private static final String DIMENSION = "minecraft:overworld";
    private static final int RED = 0xffff0000, BLUE = 0x800000ff;
    private static final BlockPos POS = new BlockPos(-65, -63, -1);
    private static final DetailStore STORE;
    static {
        if (Boolean.getBoolean("belod.checkDiagnostics")) {
            ModConfigs.dhDebug = ModConfigs.DebugMode.ALL;
            ModConfigs.detailCacheMiB = 16;
        }
        STORE = DetailStore.forLevel(DIMENSION);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static CompoundTag tiles(String state, int[]... arrays) {
        CompoundTag root = new CompoundTag(), content = new CompoundTag(), tiles = new CompoundTag();
        ListTag list = new ListTag();
        for (int[] a : arrays) list.add(new IntArrayTag(a));
        tiles.put(state, list);
        content.put("tiles", tiles);
        root.put("content", content);
        return root;
    }

    private static CompoundTag rail(float h, String bed) {
        CompoundTag root = new CompoundTag(), data = new CompoundTag();
        data.putFloat("height", h);
        data.putFloat("railHeight", 0.99f);
        if (bed != null) {
            CompoundTag info = new CompoundTag(), settings = new CompoundTag(), item = new CompoundTag();
            item.putString("id", bed);
            settings.put("bedItem", item);
            info.put("settings", settings);
            data.put("info", info);
        }
        root.put("instanceData", data);
        return root;
    }

    private static Field field(String name) throws Exception {
        Field f = LodQuadBuilder.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static IClientLevelWrapper level() {
        return (IClientLevelWrapper)Proxy.newProxyInstance(DetailSmoke.class.getClassLoader(),
                new Class[]{IClientLevelWrapper.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getDimensionName" -> DIMENSION;
                    case "getMinHeight" -> -64;
                    case "hasSkyLight" -> true;
                    case "getShade" -> 1f;
                    default -> throw new AssertionError("Unexpected level read: " + method);
                });
    }

    private static List<BufferQuad> draw(boolean lt, int height, boolean transparent) throws Exception {
        return draw(lt, height, transparent, (m, l, textures) -> {
            int[] base = new int[6];
            Arrays.fill(base, -1);
            return new DetailMaterials.Surface(null, (byte)1, new short[]{1, 2, 3, 4, 5, 6}, base, 0);
        });
    }

    @SuppressWarnings("unchecked")
    private static List<BufferQuad> draw(boolean lt, int height, boolean transparent, DetailRenderer.Surfaces atlas) throws Exception {
        var constructor = LodQuadBuilder.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var builder = constructor.newInstance();
        field("doTransparency").setBoolean(builder, true);
        DetailRenderer.drawRun(builder, level(), lt, true, true, (short)63, (short)1, (short)63, (short)height,
                POS.getX(), POS.getZ(), 0xff123456, (byte)0, (byte)15, (byte)0, 1, 1, atlas, null, null);
        return (List<BufferQuad>)field(transparent ? "transparentModelQuads" : "opaqueModelQuads").get(builder);
    }

    private static void textureAlpha() throws Exception {
        var cutout = BlockFaceTexture.createTexture(2, 2, new int[]{0, RED, 0x000000ff, RED});
        var glass = BlockFaceTexture.createTexture(2, 2, new int[]{0, 0x60ffffff, 0xa0ffffff, 0x80ffffff});
        int glassColor = DetailMaterials.modelBaseColor(glass);
        check(DetailMaterials.modelBaseColor(cutout) == RED && glassColor == 0x80ffffff, "visible texels only");
        check(DetailMaterials.modelBaseColor(BlockFaceTexture.createSolidColor(0)) == DetailMaterials.MISSING
                && DetailMaterials.modelBaseColor(BlockFaceTexture.createErrorGridTexture()) == DetailMaterials.MISSING,
                "empty and missing sprites preserve fallback");
        var clear = new Material("minecraft:white_stained_glass", -1);
        var painted = new Material(clear.state(), BLUE);
        var solid = new Material("minecraft:stone", -1);
        STORE.publish(POS, new Tiles(List.of(Box.of(0,0,0,64,256,256,clear), Box.of(64,0,0,128,256,256,painted),
                Box.of(128,0,0,256,256,256,solid)), solid, false));
        DetailRenderer.Surfaces atlas = (m, l, textures) -> {
            int[] base = new int[6];
            Arrays.fill(base, m.state().equals(clear.state()) ? glassColor : RED);
            return new DetailMaterials.Surface(null, (byte)1, new short[]{1,2,3,4,5,6}, base, 0);
        };
        var opaque = draw(true, 1, false, atlas);
        var alpha = draw(true, 1, true, atlas);
        check(opaque.size() == 6 && opaque.stream().allMatch(q -> q.color == RED), "solid next to glass stays opaque");
        check(alpha.size() == 12 && alpha.stream().filter(q -> q.color == glassColor).count() == 6
                && alpha.stream().filter(q -> q.color == 0x400000ff).count() == 6,
                "same sprite with different paints multiplies alpha once, without extra geometry");
        STORE.remove(POS);
        STORE.drain(k -> {});
        System.out.println("LT texture alpha: cutout, mixed opaque/glass, glass paint and DH buffers passed");
    }

    private static void foliage() throws Exception {
        var section = com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection.class;
        check(section.getDeclaredMethod("getAndBuildRenderData").getReturnType() == LodQuadBuilder.class
                && section.getField("pos").getType() == long.class, "DH foliage build scope target");
        int forest = 0xff509c32, swamp = 0xff728444;
        check(LeafTint.SPRUCE.color(-1, swamp, -1) == FoliageColor.getEvergreenColor(), "fixed spruce");
        check(LeafTint.BIRCH.color(-1, forest, -1) == FoliageColor.getBirchColor(), "fixed birch");
        check(LeafTint.NONE.color(0xffeeaabb, swamp, -1) == 0xffeeaabb, "naturally colored leaves");
        check(LeafTint.BIOME.color(0xff808080, forest, 0x80ff80ff) == 0x80804080, "LT paint replaces foliage and keeps alpha");
        var oak = new Material("minecraft:oak_leaves", -1);
        var log = new Material("minecraft:oak_log", -1);
        var paint = new Material(oak.state(), 0x80cc2288);
        var leaf = Box.of(0,0,0,64,256,256,oak);
        STORE.publish(POS, new Tiles(List.of(leaf, Box.of(128,0,0,256,256,256,log)), log, false));
        STORE.publish(POS.above(), new Tiles(List.of(leaf), oak, false));
        STORE.publish(POS.above(2), new Tiles(List.of(Box.of(0,0,0,64,256,256,paint)), paint, false));
        DetailRenderer.Surfaces atlas = (m, l, textures) -> {
            boolean wood = m.equals(log);
            var base = new int[6];
            Arrays.fill(base, wood ? 0xffab8640 : -1);
            return new DetailMaterials.Surface(null, (byte)1, new short[]{1,2,3,4,5,6}, base, wood ? 0 : 63,
                    wood ? LeafTint.NONE : LeafTint.BIOME);
        };
        var mask = new DetailMaterials.Surface(null, (byte)1, new short[6], new int[]{-1,-1}, 1, LeafTint.BIOME);
        check(mask.color(0, -1, swamp) == swamp && mask.color(1, -1, swamp) == -1, "respect untinted faces");
        long pos = DhSectionPos.encode((byte)6, -2, -1);
        try (var ignored = DetailFoliage.begin(pos)) {
            DetailFoliage.record(-65, -62, -1, forest);
            DetailFoliage.record(-65, -61, -1, swamp);
            DetailFoliage.record(-1, -62, -1, RED); // adjacent DH section, same relative coordinates
            try (var nested = DetailFoliage.begin(pos)) {
                check(DetailFoliage.at(-65, -63, -1, -62) == FoliageColor.getDefaultColor(), "nested build isolation");
            }
            check(DetailFoliage.at(-65, -61, -1, -61) == swamp, "top run biome");
            var quads = draw(true, 3, false, atlas);
            check(quads.size() == 18 && quads.stream().filter(q -> q.color == forest).count() == 12
                    && quads.stream().filter(q -> q.color == 0xffab8640).count() == 6, "merged LT run and non-representative oak");
            var alpha = draw(true, 3, true, atlas);
            check(alpha.size() == 6 && alpha.stream().allMatch(q -> q.y == 3 && q.color == 0x80cc2288), "painted leaves do not get a second tint");
        }
        check(DetailFoliage.at(-65, -63, -1, -62) == FoliageColor.getDefaultColor(), "no tint across builds");
        for (int i = 0; i < 3; i++) STORE.remove(POS.above(i));
        STORE.drain(k -> {});
        System.out.println("LT foliage: merged and mixed runs, biome boundaries, fixed colors, texture, paint and alpha passed");
    }

    private static void marker(String id, int expected) {
        var state = (IBlockStateWrapper)Proxy.newProxyInstance(DetailSmoke.class.getClassLoader(),
                new Class[]{IBlockStateWrapper.class}, (p, method, args) -> id);
        var param = new DhApiBlockModelOverrideEvent.EventParam(state);
        new DetailModelEvent().onBlockModelOverridden(new DhApiEventParam<>(param));
        check(!param.getKeepBlockModel() && param.getAddedQuads().size() == 1
                && param.getAddedQuads().getFirst().yByCorner[0] * 256 == expected, "marker: " + id);
    }

    // A method signature check alone would not detect a moved field read or renamed @Local.
    private static void textureHook() throws Exception {
        ClassNode owner = new ClassNode();
        try (var in = ColumnRenderBufferBuilder.class.getResourceAsStream("ColumnRenderBufferBuilder.class")) {
            new ClassReader(in).accept(owner, ClassReader.SKIP_FRAMES);
        }
        var build = owner.methods.stream().filter(m -> m.name.equals("makeLodRenderData")).findFirst().orElseThrow();
        int count = 0;
        for (var op : build.instructions) {
            if (!(op instanceof FieldInsnNode field) || !field.owner.equals(Type.getInternalName(BlockRenderSet.class))
                    || !field.name.equals("faceTileIds") || !field.desc.equals("[S")) continue;
            count++;
            int index = build.instructions.indexOf(op);
            for (String name : List.of("faceSet", "modelSet", "data", "relX", "relZ")) {
                String desc = switch (name) {
                    case "data" -> "J";
                    case "relX", "relZ" -> "I";
                    default -> Type.getDescriptor(BlockRenderSet.class);
                };
                check(build.localVariables.stream().anyMatch(v -> v.name.equals(name) && v.desc.equals(desc)
                        && build.instructions.indexOf(v.start) <= index && build.instructions.indexOf(v.end) > index),
                        "DH box texture local " + name);
            }
        }
        check(count == 1, "DH faceTileIds access");
        int calls = 0;
        for (var op : build.instructions) {
            if (!(op instanceof org.objectweb.asm.tree.MethodInsnNode call) || !call.owner.equals(owner.name)
                    || !call.name.equals("addRenderDataPointToBuilder")) continue;
            calls++;
            int pc = build.instructions.indexOf(call);
            for (String name : List.of("renderSet", "modelSet", "data", "relX", "relZ", "thisDetailLevel")) {
                check(build.localVariables.stream().anyMatch(v -> v.name.equals(name)
                        && build.instructions.indexOf(v.start) <= pc && build.instructions.indexOf(v.end) > pc),
                        "transition hook local " + name);
            }
        }
        check(calls == 1, "single DH render-point dispatch site");
    }

    private static void boxTextures() {
        short[] missing = {88, 88, 88, 88, 88, 88}, stone = {1, 2, 3, 4, 5, 6};
        var level = level();
        var state = "littletiles:tiles_rendered_STATE_{waterlogged:false}";
        var material = new Material("minecraft:stone", RED);
        var red = tiles(material.state(), new int[]{RED}, new int[]{0,0,0,0,16,16,16});
        var blue = tiles(material.state(), new int[]{BLUE}, new int[]{0,0,0,0,16,16,16});
        DetailRenderer.Surfaces atlas = (m, l, textures) -> {
            check(textures && m.equals(material), "paint and texture must use the same sample");
            return new DetailMaterials.Surface(null, (byte)1, stone, new int[6], 0);
        };
        long point = RenderDataPointUtil.createDataPoint(2, 0, RED, 15, 0, 0);
        for (int d = 0; d <= 3; d++) {
            long section = DhSectionPos.encode((byte)(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + d), d == 0 ? -2 : -1, -1);
            int relX = d == 0 ? 63 : 63 - (64 >> d);
            check(DetailRenderer.boxTextures(missing, state, level, section, d, relX, 63, point, atlas) == null,
                    "no snapshot must not use the missing sprite");
            STORE.capture(POS, red, true, false);
            check(DetailRenderer.boxTextures(missing, state, level, section, d, relX, 63, point, atlas) == stone,
                    "negative coordinates, top of run, opposite corner at detail " + d);
            check(DetailRenderer.boxTextures(missing, "minecraft:dirt", level, section, d, relX, 63, point, atlas) == missing,
                    "ordinary DH sets untouched");
            STORE.remove(POS);
        }
        STORE.capture(POS, red, true, false);
        STORE.capture(POS.west(), red, true, false);
        STORE.capture(POS.north().west(), blue, true, false);
        STORE.capture(POS.north(), rail(.25f, "minecraft:gravel"), false, true);
        check(material.equals(STORE.representative(true, -66, -63, -2, 1)), "plurality beats the corner");
        check(STORE.representative(false, -66, -63, -2, 1).state().equals("minecraft:gravel"), "ignore other BE type");
        for (var pos : List.of(POS, POS.west(), POS.north(), POS.north().west())) STORE.remove(pos);
        var changes = new java.util.HashSet<Long>();
        STORE.drain(changes::add);
        check(changes.size() == 2, "refresh budget shared by all layers");
        STORE.drain(changes::add);
        check(changes.equals(java.util.Set.of(DhSectionPos.encode((byte)6, -2, -1),
                DhSectionPos.encode((byte)7, -1, -1), DhSectionPos.encode((byte)8, -1, -1), DhSectionPos.encode((byte)9, -1, -1))), "refresh observed layers");
    }

    private static void reduction() {
        var material = new Material("minecraft:stone", RED);
        var blue = new Material("minecraft:stone", BLUE);
        var pieces = new TileBuilder(32, 16);
        for (int x = 0; x < 24; x++) pieces.add(x < 12 ? material : blue, x, 3, 1, x + 1, 5, 32);
        var joined = pieces.build();
        check(!joined.approximate() && joined.boxes().size() == 2 && joined.boxes().getFirst().max(0) == 96,
                "exact adjacent union stops at a paint change");
        var weighted = new TileBuilder(16, 16);
        weighted.add(blue, 0, 0, 0, 7, 1, 16);
        weighted.add(material, 7, 0, 0, 11, 1, 16);
        weighted.add(material, 12, 0, 0, 16, 1, 16);
        check(material.equals(weighted.build().representative()), "total volume beats largest fragment");
        var panel = new TileBuilder(32, 16);
        for (int z = 0; z < 32; z += 2) for (int x = 0; x < 32; x += 2) {
            if (x < 12 || x >= 20) panel.add(x < 12 ? material : blue, x, 2, z, x + 1, 3, z + 1);
        }
        var bands = panel.build();
        check(bands.approximate() && bands.boxes().size() == 2 && bands.boxes().getFirst().max(0) == 96
                && bands.boxes().getLast().min(0) == 160 && bands.boxes().getLast().material().equals(blue)
                && bands.boxes().stream().allMatch(b -> b.min(1) == 16 && b.max(1) == 24), "8^3 thin panel with gap");
        var checks = new TileBuilder(16, 16);
        for (int z = 0; z < 16; z += 2) for (int x = 0; x < 16; x += 2) {
            if ((x + z) % 4 == 0) checks.add(x < 8 ? material : blue, x, 0, z, x + 1, 1, z + 1);
        }
        var low = checks.build();
        check(low.approximate() && low.boxes().size() == 2 && low.boxes().getLast().min(0) == 128,
                "4^3 fallback keeps two colors");
        var noisy = new TileBuilder(16, 16);
        for (int i = 0; i < 64; i++) {
            int x = i % 4 * 4, y = i / 4 % 4 * 4, z = i / 16 * 4;
            noisy.add(new Material("minecraft:stone", RED + i), x, y, z, x + 1, y + 1, z + 1);
        }
        var bounded = noisy.build();
        check(bounded.approximate() && bounded.boxes().size() == 1 && bounded.boxes().getFirst().max(2) == 208,
                "over budget keeps bounds, not just first boxes");
    }

    // Optional parity test against the local LittleTiles / CreativeCore jars, without a compile dependency.
    private static void liveFormat() throws Exception {
        var type = Class.forName("team.creative.littletiles.common.math.box.LittleBox");
        var create = type.getMethod("createExtended", int[].class);
        int[] corners = {3, 7, 1, 5, 2, 6, 0, 4};
        for (int flag = 0; flag < 24; flag++) {
            int corner = corners[flag / 3], axis = flag % 3;
            int offset = (corner & (1 << axis)) == 0 ? 3 : -3;
            int[] values = {0, 0, 0, 0, 16, 16, 16, Integer.MIN_VALUE | (1 << flag), offset << 16};
            Object actual = create.invoke(null, (Object)values);
            Object[] points = (Object[])actual.getClass().getMethod("getTiltedCorners").invoke(actual);
            var tilt = Tilt.decode(values, 1, 16);
            for (int i = 0; i < 8; i++) for (int a = 0; a < 3; a++) {
                float coord = points[i].getClass().getField("xyz".substring(a, a + 1)).getFloat(points[i]);
                check(tilt.coordinate(corners[i], a) == coord * 16, "LT corner mapping " + flag);
            }
        }
        System.out.println("LittleTiles parity: 24 corner offsets passed");
    }

    private static Tiles transformed() throws Exception {
        // Lower east top corners EUN/EUS by 16/16. Signed offsets are high half first.
        int[] slope = {0,0,0,0,16,16,16, 0x80000012, 0xfff0fff0};
        var tag = tiles("minecraft:stone", new int[]{RED}, slope);
        var tiles = DetailSnapshot.readTiles(tag);
        var box = tiles.boxes().getFirst();
        check(!tiles.approximate() && box.tilt() != null && box.tilt().coordinate(3, 1) == 0
                && box.tilt().coordinate(7, 1) == 0 && box.tilt().coordinate(2, 1) == 256, "signed corner offsets");
        var live = new TileBuilder(16);
        live.addArray(box.material(), Arrays.copyOfRange(slope, 1, slope.length), 0);
        check(live.build().equals(tiles), "NBT and live transform parity");
        STORE.capture(POS, tag, true, false);
        var drawn = draw(true, 1, false);
        check(drawn.size() == 8 && drawn.stream().allMatch(q -> q.color == RED && q.textureTileId > 0),
                "wedge: 3 pairs + 2 triangles; collapsed east face omitted");
        STORE.remove(POS);
        var first = BoxFace.UP.quad(box, 0);
        slope[7] |= 1 << 25;
        var flipped = DetailSnapshot.readTiles(tiles("minecraft:stone", slope)).boxes().getFirst();
        check(!Arrays.equals(first.cornerPositions, BoxFace.UP.quad(flipped, 0).cornerPositions), "flipped diagonal");
        // Extend the slope below the box: LT must cut it at x=1/2 and add the bottom cap.
        slope[7] = 0x80000012;
        slope[8] = 0xffe0ffe0;
        var clipped = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{RED}, slope));
        if (Boolean.getBoolean("belod.checkLiveFormat")) {
            check(!clipped.approximate(), "external control point clipped");
            var mesh = clipped.boxes().getFirst().tilt().mesh();
            check(mesh.end(5) == 8 && mesh.end(0) == 2, "clipped wedge closed by bottom cap");
            int maxX = 0;
            for (int i = 0; i < mesh.end(5); i++) for (int j = 0; j < 3; j++) {
                int p = mesh.vertex(i, j);
                maxX = Math.max(maxX, p & 511);
                check((p & 511) * 2 + ((p >>> 9) & 511) <= 256, "clipped wedge half space");
            }
            check(maxX == 128, "clipped intersection, not clamped corner");
            var captured = new TileBuilder(16);
            captured.addArray(box.material(), Arrays.copyOfRange(slope, 1, slope.length), 0);
            check(captured.build().equals(clipped), "clipped NBT / live parity");
            var bytes = SnapshotCodec.encode(clipped);
            check(SnapshotCodec.decode(bytes).equals(clipped), "clipped palette round trip");
            STORE.publish(POS, clipped);
            var faces = draw(true, 1, false);
            check(faces.size() == 8 && faces.stream().allMatch(q -> q.color == RED && q.textureTileId > 0), "clipped DH geometry, paint and texture");
            STORE.remove(POS);
            System.out.println("LittleTiles clipped wedge: bounds, caps, paint and SQLite payload passed");
        } else check(clipped.approximate(), "bounds fallback without LT");
        check(DetailSnapshot.readTiles(tiles("minecraft:stone", Arrays.copyOf(slope, 8))).approximate(), "truncated tilt");
        var budget = new TileBuilder(64);
        for (int i = 0; i < 32; i++) budget.add(box.material(), i * 2, 0, 0, i * 2 + 1, 16, 1);
        check(budget.build().boxes().size() == 32, "32 distinct slats retained by default");
        return tiles;
    }

    private static void persistence(Tiles slope) throws Exception {
        var rail = new Rail(8, 120, "minecraft:gravel", POS.east());
        var empty = new Tiles(List.of(), null, false);
        for (DetailSnapshot value : List.of(slope, rail, empty)) {
            byte[] bytes = SnapshotCodec.encode(value);
            check(value.equals(SnapshotCodec.decode(bytes)), "codec round trip");
            check(java.util.Objects.equals(value.previewValue(), SnapshotCodec.decodePreview(bytes)), "palette prefix round trip");
            try {
                SnapshotCodec.decode(Arrays.copyOf(bytes, bytes.length - 1));
                throw new AssertionError("truncated payload accepted");
            } catch (IOException expected) { }
        }
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "detail-smoke-");
        var file = dir.resolve("test.db");
        var writer = new DetailStore();
        writer.open(file);
        writer.publish(POS, empty);
        writer.publish(POS, slope);
        writer.publish(POS.above(), rail);
        writer.publish(POS.above(2), slope);
        writer.close().get(10, TimeUnit.SECONDS);
        check(Files.size(file) > 0, "database actually written");
        var reader = new DetailStore();
        reader.open(file);
        reader.get(-65, -63, -1);
        reader.remove(POS.above());
        reader.publish(POS.above(2), empty);
        awaitSnapshot(reader, slope);
        check(reader.get(-65, -62, -1) == null && empty.equals(reader.get(-65, -61, -1)), "live edits win over late reads");
        var changes = new java.util.HashSet<Long>();
        reader.drain(changes::add);
        check(changes.contains(DhSectionPos.encode((byte)6, -2, -1)), "restore triggers mesh refresh");
        reader.close().get(10, TimeUnit.SECONDS);
        var reopened = new DetailStore();
        reopened.open(file);
        awaitSnapshot(reopened, slope);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!reopened.contains(POS.above(2).asLong()) && System.nanoTime() < until) Thread.sleep(10);
        reopened.close().get(10, TimeUnit.SECONDS);
        check(reopened.get(-65, -62, -1) == null && empty.equals(reopened.get(-65, -61, -1)), "delete persisted and whole chunk restored");
        // Force eviction and immediately rebuild the same mesh. The old 10 s recent-read
        // filter hid the required row here even though it was present on disk.
        var tiny = new DetailStore(1300);
        tiny.open(file);
        for (int round = 0; round < 3; round++) {
            awaitSnapshot(tiny, slope);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (tiny.reading(POS.asLong()) && System.nanoTime() < deadline) Thread.sleep(5);
            var repaired = new java.util.ArrayList<Long>();
            tiny.drain(k -> { throw new AssertionError("disk restore fanned out to neighbours"); }, repaired::add);
            check(repaired.equals(List.of(DhSectionPos.encode((byte)6, -2, -1))), "one repair per cold chunk");
            check(tiny.get(-65, -62, -1) == null && !tiny.reading(POS.asLong()), "known absent row does not poll disk");
            tiny.publish(POS.east(32 + round * 16), slope);
            tiny.publish(POS.east(128 + round * 16), slope);
            check(!tiny.contains(POS.asLong()), "test forced whole chunk eviction");
            check(slope.representative().equals(tiny.representative(true, -65, -63, -1, 0)), "evicted LT keeps its material");
            check(slope.representative().equals(tiny.representative(true, -66, -63, -2, 1)), "sparse preview votes");
            check(!tiny.reading(POS.asLong()), "preview and known holes do not reload geometry for color only");
        }
        tiny.close().get(10, TimeUnit.SECONDS);
        Files.delete(file);
        Files.delete(dir);
    }

    // Fill a burst before the writer can detach a batch. With the former 32K cap,
    // the tail and the deletion silently disappeared. Cross the pacing threshold too.
    private static void writeBurst(Tiles tiles) throws Exception {
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "burst-smoke-");
        var file = dir.resolve("test.db");
        var rail = new Rail(8, 120, "minecraft:gravel", POS.east());
        var deleted = new BlockPos(0, 0, -16);
        var seed = new DetailStore();
        seed.open(file);
        seed.publish(deleted, tiles);
        seed.close().get(10, TimeUnit.SECONDS);

        int count = 73728;
        var writer = new DetailStore();
        synchronized (writer) {
            // Some packets arrive before the multiplayer world path is known.
            for (int i = 0; i < count; i++) {
                if (i == 35840) writer.open(file);
                if (i == 40960) writer.remove(deleted);
                writer.publish(new BlockPos(i & 255, i >>> 8, 0), (i & 1) == 0 ? tiles : rail);
            }
            writer.publish(BlockPos.ZERO, rail);
        }
        writer.close().get(15, TimeUnit.SECONDS);
        var seen = new java.util.BitSet(count);
        try (var db = java.sql.DriverManager.getConnection("jdbc:dh_sqlite:" + file); var table = new SnapshotTable(db)) {
            var ltBytes = SnapshotCodec.encode(tiles);
            var irBytes = SnapshotCodec.encode(rail);
            for (int x = 0; x < 256; x += 16) {
                table.read(SnapshotCache.chunk(BlockPos.asLong(x, 0, 0)), (pos, bytes) -> {
                    int index = BlockPos.getX(pos) + 256 * BlockPos.getY(pos);
                    check(BlockPos.getZ(pos) == 0 && index >= 0 && index < count && !seen.get(index), "burst position");
                    check(Arrays.equals(bytes, index == 0 || (index & 1) != 0 ? irBytes : ltBytes), "burst payload");
                    seen.set(index);
                });
            }
            table.read(SnapshotCache.chunk(deleted.asLong()), (pos, bytes) -> { throw new AssertionError("lost deletion"); });
        }
        check(seen.cardinality() == count, "all burst edits persisted, got " + seen.cardinality());
        Files.delete(file);
        Files.delete(dir);
        System.out.println("Snapshot burst passed: " + count + " LT/IR positions, overwrite and deletion after reopen");
    }

    private static void awaitSnapshot(DetailStore store, Tiles expected) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (store.get(-65, -63, -1) == null && System.nanoTime() < until) Thread.sleep(10);
        check(expected.equals(store.get(-65, -63, -1)), "asynchronous database read");
    }

    private static void previewIndex() {
        long chunk = SnapshotCache.chunk(POS.asLong());
        for (int count : new int[]{4096, 4097}) {
            var builder = new SnapshotCache.PreviewBuilder(8);
            for (int i = 0; i < count; i++) {
                // Reverse order across the signed Y boundary, including both extreme heights.
                long key = BlockPos.asLong(-65 - (i >>> 12), 2047 - (i & 4095), -1);
                builder.add(key, new Material("minecraft:stone", RED + i));
            }
            var preview = builder.build(true);
            check((preview.wideIds() != null) == (count > 4096), "wide palette threshold");
            for (int i = 0; i < count; i++) {
                long key = BlockPos.asLong(-65 - (i >>> 12), 2047 - (i & 4095), -1);
                check(preview.get(key).argb() == RED + i, "signed height and palette index");
                check(preview.lookup(ChunkCodec.position(chunk, preview.local(i))) == preview.value(i), "preview reverse index");
            }
            check(preview.lookup(POS.north().asLong()) == null, "hole next to a packed cell");
        }
    }

    private static void awaitReads(DetailStore store, BlockPos pos) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (store.reading(pos.asLong()) && System.nanoTime() < until) Thread.sleep(5);
        synchronized (store) { check(!store.reading(pos.asLong()), "read did not finish"); }
    }

    private static void colorReads() throws Exception {
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "color-smoke-");
        var file = dir.resolve("test.db");
        var paint = new Material("minecraft:stone", BLUE);
        var tiles = new Tiles(List.of(Box.of(0,0,0,256,128,256,paint)), paint, false);
        var child = new Rail(0, 52, "", POS.east());
        var parent = new Rail(0, 32, "minecraft:gravel", null);
        var writer = new DetailStore();
        writer.open(file);
        writer.publish(POS, tiles);
        writer.publish(POS.above(), child);
        writer.publish(POS.east(), parent);
        writer.close().get(10, TimeUnit.SECONDS);

        var store = new DetailStore();
        store.open(file);
        store.representative(true, -66, -63, -2, 1);
        awaitReads(store, POS);
        check(paint.equals(store.representative(true, -65, -63, -1, 0)), "D0 color reuses coarse palette and paint");
        check(!store.contains(POS.asLong()) && !store.reading(POS.asLong()), "color did not load geometry");
        check(child.equals(store.model(-65, -62, -1)) && !store.reading(POS.asLong()), "IR preview supplies bed height");
        synchronized (store) {
            check(store.peekRail(-64, -63, -1) == null && !store.reading(POS.east().asLong()), "culling cannot queue a read");
            check(!store.occludesBed(child) && !store.reading(POS.east().asLong()), "culling cannot request an IR parent");
            store.bed(child, -65, -1);
            check(store.reading(POS.east().asLong()), "parent lookup requests palette");
        }
        awaitReads(store, POS.east());
        check(store.occludesBed(child), "known bed occludes shared face");
        check(parent.bed().equals(store.bed(child, -65, -1).state()) && !store.contains(POS.east().asLong()), "cross-section parent preview");
        var local = new java.util.ArrayList<Long>();
        while (store.dirtyCount() != 0) store.drain(k -> { throw new AssertionError("palette reloaded neighbors"); }, local::add);
        check(local.contains(DhSectionPos.encode((byte)6, -2, -1)), "parent preview repairs child mesh");
        store.model(-65, -63, -1);
        awaitReads(store, POS);
        check(store.contains(POS.asLong()) && tiles.equals(store.model(-65, -63, -1)), "model loads geometry after palette");
        store.close().get(10, TimeUnit.SECONDS);

        var cold = new DetailStore();
        cold.open(file);
        synchronized (cold) { // prevent the worker from publishing between requests
            cold.representative(true, -66, -63, -2, 1);
            cold.model(-65, -63, -1);
        }
        awaitReads(cold, POS);
        check(cold.contains(POS.asLong()) && cold.dirtyCount() == 2, "promotion preserves model and coarse repairs");
        cold.publish(POS, parent);
        var edits = new java.util.ArrayList<Long>();
        cold.drain(edits::add, k -> { throw new AssertionError("edit lost neighbor refresh"); });
        check(edits.size() == 2, "edit upgrades both pending repairs in place");
        cold.representative(true, 0, 0, 0, 0);
        awaitReads(cold, BlockPos.ZERO);
        synchronized (cold) {
            cold.representative(true, 0, 0, 0, 0);
            check(!cold.reading(0) && cold.dirtyCount() == 0, "empty samples do not poll or repair");
        }
        cold.close().get(10, TimeUnit.SECONDS);
        Files.delete(file);
        Files.delete(dir);
    }

    private static void distanceTiers() throws Exception {
        // POS belongs to the negative-coordinate DH region centred at (-96, -32).
        ModConfigs.dhDetailDistance = 128;
        ModConfigs.Session.beginClientWorld();
        try {
            STORE.drain(k -> {});
            STORE.updateDistance(128, -32, null);
            var shell = draw(true, 1, false);
            check(shell.size() == 6 && shell.stream().allMatch(q -> q.color == RED && q.textureTileId > 0), "painted LT shell");
            STORE.updateDistance(128, -32, (x, z) -> x > 0);
            check(draw(true, 1, false).size() == 6, "outside zoom cone");
            STORE.updateDistance(128, -32, (x, z) -> x == -96 && z == -32);
            check(draw(true, 1, false).size() == 10, "zoom restores exact mesh");
            var dirty = new java.util.ArrayList<Long>();
            STORE.drain(k -> { throw new AssertionError("unexpected neighbour reload"); }, dirty::add);
            check(dirty.size() == 1, "one local promotion");
            STORE.updateDistance(128, -32, null);
            check(draw(true, 1, false).size() == 10, "zoom release hold");
            for (int i = 0; i < 21; i++) STORE.sampleDistance();
            STORE.updateDistance(128, -32, null);
            check(draw(true, 1, false).size() == 6, "zoom expiration");
            STORE.updateDistance(30, -32, null);
            STORE.updateDistance(50, -32, null);
            check(draw(true, 1, false).size() == 10, "distance hysteresis");
            STORE.updateDistance(80, -32, null);
            check(draw(true, 1, false).size() == 6, "distance demotion");
        } finally {
            ModConfigs.dhDetailDistance = 0;
            ModConfigs.Session.beginClientWorld();
        }
        check(draw(true, 1, false).size() == 10, "disabled distance cap");
        System.out.println("DH LT distance passed: shell, paint, zoom, local reload, cooldown, hysteresis and off");
    }

    private static void zoomWindow() {
        var zoom = new DetailStore.ZoomWindow(new DetailDatabase.ReadTotals(0, 0, 0, 0), 0);
        check(!zoom.sample(4, 21, 0), "start zoom");
        for (int i = 0; i < 39; i++) check(!zoom.sample(1, 0, 8), "wait for late repairs");
        check(!zoom.sample(2, 3, 1), "combine quick repeated zooms");
        for (int i = 0; i < 40; i++) check(zoom.sample(1, 0, 0) == (i == 39), "end once after release");
        check(zoom.peakReads == 21 && zoom.peakDirty == 8 && zoom.held == 2 && zoom.peakZoom == 4, "zoom peaks");
    }

    private static void repairOrder() {
        var store = new DetailStore();
        var repairs = new java.util.ArrayList<Long>();
        for (int i = 0; i < 8; i++) {
            store.model(64 * i, 0, 0);
            store.remove(new BlockPos(64 * i, 0, 0));
        }
        store.representative(true, -128, 0, 0, 1);
        store.remove(new BlockPos(-128, 0, 0));
        for (int i = 0; i < 5; i++) {
            store.remove(BlockPos.ZERO); // noisy section cannot jump the queue
            store.drain(repairs::add);
        }
        check(repairs.remove(3) == DhSectionPos.encode((byte)7, -1, 0), "coarse repair cannot starve");
        for (int i = 0; i < 8; i++) check(repairs.get(i) == DhSectionPos.encode((byte)6, i, 0), "FIFO repair " + i);

        var small = new DetailStore(800);
        var empty = new Tiles(List.of(), null, false);
        for (int i = 0; i < 52; i++) {
            small.model(64 * i, 0, 0);
            small.publish(new BlockPos(64 * i, 0, 0), empty);
        }
        small.drain(k -> {});
        check(small.dirtyCount() == 48 && small.deferGeometry(), "busy cache limits read-ahead");
        small.drain(k -> {});
        check(!small.deferGeometry(), "repair progress reopens admission");
    }

    private static void chunkStorage() throws Exception {
        var red = new Material("minecraft:stone", RED);
        var blue = new Material("minecraft:stone", BLUE);
        byte[] first = SnapshotCodec.encode(new Tiles(List.of(Box.of(0,0,0,256,128,256,red)), red, true));
        first[0] = 1;
        byte[] second = SnapshotCodec.encode(new Tiles(List.of(Box.of(0,0,0,256,128,256,blue)), blue, true));
        second[0] = 1;
        long key = SnapshotCache.chunk(POS.asLong());
        long bottom = BlockPos.asLong(-80, -2048, -16), top = BlockPos.asLong(-65, 2047, -1);
        var cells = java.util.Map.of(bottom, first, top, first.clone(), POS.asLong(), second);
        byte[] packed = ChunkCodec.encode(key, cells);
        var result = ChunkCodec.decode(key, packed);
        check(result.size() == 3 && result.get(bottom) == result.get(top), "share equal bytes at signed Y limits");
        check(Arrays.equals(first, result.get(top)) && Arrays.equals(second, result.get(POS.asLong())), "V1 and ARGB survive packing");
        packed[packed.length - 1] ^= 1;
        try {
            ChunkCodec.decode(key, packed);
            throw new AssertionError("accepted damaged checksum");
        } catch (IOException expected) { /* no partial chunk */ }
        try {
            ChunkCodec.decode(key, Arrays.copyOf(packed, packed.length / 2));
            throw new AssertionError("accepted truncated data");
        } catch (IOException expected) { /* no partial chunk */ }

        Class.forName("dh_sqlite.JDBC");
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "migration-");
        var file = dir.resolve("test.db");
        String url = "jdbc:dh_sqlite:" + file;
        try (var db = java.sql.DriverManager.getConnection(url); var table = new SnapshotTable(db);
             var insert = db.prepareStatement("INSERT INTO snapshots VALUES(?,?,?)")) {
            for (int i = 0; i < 65; i++) {
                long pos = BlockPos.asLong(16 * i, -64, 0);
                insert.setLong(1, SnapshotCache.chunk(pos));
                insert.setLong(2, pos);
                insert.setBytes(3, first);
                insert.executeUpdate();
            }
            table.migrateBatch();
            check(table.migrated() > 0 && table.migrated() < 65, "migration bounded and resumable");
        }
        try (var db = java.sql.DriverManager.getConnection(url); var table = new SnapshotTable(db)) {
            var restored = new java.util.HashMap<Long, byte[]>();
            table.read(0, restored::put);
            table.read(64, restored::put);
            check(restored.size() == 2, "mixed legacy and packed reads after restart");
            while (table.migrating()) table.migrateBatch();
            for (int i = 0; i < 65; i++) table.read(i, restored::put);
            check(restored.size() == 65 && restored.values().stream().allMatch(b -> Arrays.equals(first, b)), "lossless migration");
            try (var st = db.createStatement(); var r = st.executeQuery("SELECT count(*) FROM snapshots")) {
                check(r.next() && r.getInt(1) == 0, "committed rows removed");
            }
        }
        Files.delete(file);
        Files.delete(dir);
        System.out.println("Chunk storage: signed positions, paint, checksum, partial migration and restart passed");
    }

    private static void scanBurst() throws Exception {
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "scan-burst-");
        var file = dir.resolve("test.db");
        var store = new DetailStore();
        var started = new java.util.concurrent.CountDownLatch(8);
        var gate = new java.util.concurrent.CompletableFuture<Void>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        store.open(file, (chunk, visitor) -> {
            var tag = tiles("minecraft:stone", new int[]{0,0,0,0,16,8,16});
            tag.putString("id", "littletiles:tiles");
            tag.putInt("x", chunk.x << 4); tag.putInt("y", -63); tag.putInt("z", chunk.z << 4);
            var root = new CompoundTag();
            var list = new ListTag();
            list.add(tag);
            root.put("block_entities", list);
            root.acceptAsRoot(visitor);
            calls.incrementAndGet();
            started.countDown();
            return gate.thenRun(() -> {});
        });
        var positions = new java.util.ArrayList<Long>();
        for (int x = -64; x < 0; x += 16) for (int z = -64; z < 0; z += 16) {
            positions.add(BlockPos.asLong(x, -63, z));
            store.model(x, -63, z);
        }
        check(started.await(5, TimeUnit.SECONDS), "bounded scan window opens");
        check(calls.get() == 8, "scan concurrency limit");
        gate.complete(null);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (positions.stream().anyMatch(store::reading) && System.nanoTime() < end) Thread.sleep(5);
        store.close().get(10, TimeUnit.SECONDS);
        check(calls.get() == 16 && positions.stream().allMatch(store::contains), "all queued scans completed once");
        var repaired = new java.util.ArrayList<Long>();
        store.drain(k -> { throw new AssertionError("scan refreshed neighbors"); }, repaired::add);
        check(repaired.equals(List.of(DhSectionPos.encode((byte)6, -1, -1))), "one DH refresh for sixteen MC chunks");
        Files.delete(file);
        Files.delete(dir);
    }

    private static void savedChunk() throws Exception {
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "saved-chunk-");
        var file = dir.resolve("test.db");
        var root = new CompoundTag();
        var list = new ListTag();
        for (BlockPos pos : List.of(POS, POS.above(), POS.east())) {
            var tag = tiles("minecraft:stone", new int[]{0,0,0,0,16,8,16});
            tag.putString("id", "littletiles:tiles");
            tag.putInt("x", pos.getX()); tag.putInt("y", pos.getY()); tag.putInt("z", pos.getZ());
            list.add(tag);
        }
        root.put("block_entities", list);
        var scans = new java.util.concurrent.atomic.AtomicInteger();
        var started = new java.util.concurrent.CountDownLatch(1);
        var wait = new java.util.concurrent.CompletableFuture<Void>();
        var store = new DetailStore();
        store.open(file, (chunk, visitor) -> {
            scans.incrementAndGet();
            root.acceptAsRoot(visitor);
            started.countDown();
            return wait;
        });
        store.representative(true, -66, -63, -2, 1);
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (store.reading(POS.asLong()) && System.nanoTime() < limit) Thread.sleep(5);
        check(scans.get() == 0, "no region scan from coarse sampling");
        for (int i = 0; i < 100; i++) store.model(-65, -63, -1);
        check(started.await(5, TimeUnit.SECONDS), "cold model requests vanilla scan");
        var live = new Tiles(List.of(), null, false);
        store.publish(POS.above(), live);
        wait.complete(null);
        awaitSnapshot(store, DetailSnapshot.readTiles(list.getCompound(0)));
        check(live.equals(store.get(-65, -62, -1)), "live data wins over saved scan");
        check(!store.contains(POS.east().asLong()), "reject out of chunk block entities");
        store.close().get(10, TimeUnit.SECONDS);
        var restored = new DetailStore();
        restored.open(file, (chunk, visitor) -> {
            scans.incrementAndGet();
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        });
        restored.model(-65, -63, -1);
        awaitSnapshot(restored, DetailSnapshot.readTiles(list.getCompound(0)));
        restored.close().get(10, TimeUnit.SECONDS);
        check(scans.get() == 1, "persisted scan does not re-read region");

        // A V1 approximate box stays visible while the matching saved tag is recaptured.
        var old = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{0,0,0,0,16,16,16}));
        byte[] v1 = SnapshotCodec.encode(new Tiles(old.boxes(), old.representative(), true));
        v1[0] = 1;
        Files.delete(file);
        file = dir.resolve("legacy.db");
        try (var db = java.sql.DriverManager.getConnection("jdbc:dh_sqlite:" + file);
             var st = db.createStatement()) {
            st.execute("CREATE TABLE snapshots(chunk INTEGER, pos INTEGER, data BLOB, PRIMARY KEY(chunk,pos)) WITHOUT ROWID");
            try (var insert = db.prepareStatement("INSERT INTO snapshots VALUES(?,?,?)")) {
                insert.setLong(1, SnapshotCache.chunk(POS.asLong()));
                insert.setLong(2, POS.asLong()); insert.setBytes(3, v1);
                check(insert.executeUpdate() == 1, "seed legacy row");
                insert.setLong(2, POS.above().asLong()); insert.setBytes(3, SnapshotCodec.encode(live));
                insert.executeUpdate();
            }
        }
        var upgrade = new DetailStore();
        var release = new java.util.concurrent.CompletableFuture<Void>();
        var upgrading = new java.util.concurrent.CountDownLatch(1);
        upgrade.open(file, (chunk, visitor) -> {
            root.acceptAsRoot(visitor);
            upgrading.countDown();
            return release;
        });
        var legacy = (Tiles)SnapshotCodec.decode(v1);
        check(legacy.representative().equals(SnapshotCodec.decodePreview(v1)), "V1 preview paint");
        check(legacy.legacyApproximation(), "legacy fallback marked for upgrade");
        awaitSnapshot(upgrade, legacy);
        check(legacy.equals(upgrade.model(-65, -63, -1)) && upgrading.await(5, TimeUnit.SECONDS), "lazy upgrade on model demand");
        check(legacy.equals(upgrade.get(-65, -63, -1)), "old model remains visible during upgrade");
        release.complete(null);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (upgrade.reading(POS.asLong()) && System.nanoTime() < end) Thread.sleep(5);
        awaitSnapshot(upgrade, DetailSnapshot.readTiles(list.getCompound(0)));
        check(live.equals(upgrade.get(-65, -62, -1)), "upgrade preserves exact neighbors");
        upgrade.close().get(10, TimeUnit.SECONDS);
        Files.delete(file);
        Files.delete(dir);
    }

    private static <T> T lightWrapper(Class<T> type, String id) {
        return type.cast(Proxy.newProxyInstance(DetailSmoke.class.getClassLoader(), new Class[]{type}, (p, method, args) -> switch (method.getName()) {
            case "hashCode" -> id.hashCode();
            case "equals" -> p == args[0];
            case "allowApiModelOverride" -> id.startsWith("littletiles:");
            case "isAir" -> id.equals("minecraft:air");
            case "getSerialString", "toString" -> id;
            default -> throw new AssertionError(method);
        }));
    }

    private static void skylight() throws Exception {
        var left = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{0,0,0,0,8,16,16}));
        var right = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{0,8,0,0,16,16,16}));
        var slab = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{0,0,0,0,16,1,16}));
        long holes = DetailLighting.openings(left, 1);
        check(Long.bitCount(holes) == 32 && DetailLighting.transmitted(15, holes, 1) == 12, "open shaft attenuates");
        check((holes & DetailLighting.openings(right, 1)) == 0, "staggered windows block vertical rays");
        check(DetailLighting.openings(left, 0) == 0 && DetailLighting.openings(slab, 1) == 0, "thin wall and roof block across their normal");
        check(DetailLighting.transmitted(0, holes, 1) == 0 && DetailLighting.openings(null, 1) == 0, "no invented skylight");
        var biome = lightWrapper(IBiomeWrapper.class, "minecraft:plains");
        try (var source = FullDataSourceV2.createEmpty(DhSectionPos.encode((byte)6, -2, -1))) {
            int lt = source.mapping.addIfNotPresentAndGetId(biome, lightWrapper(IBlockStateWrapper.class, "littletiles:tiles"));
            int air = source.mapping.addIfNotPresentAndGetId(biome, lightWrapper(IBlockStateWrapper.class, "minecraft:air"));
            int stone = source.mapping.addIfNotPresentAndGetId(biome, lightWrapper(IBlockStateWrapper.class, "minecraft:stone"));
            var points = LongArrayList.of(FullDataPointUtil.encode(lt, 1, 4, (byte)0, (byte)15),
                    FullDataPointUtil.encode(air, 2, 2, (byte)0, (byte)0), FullDataPointUtil.encode(stone, 1, 1, (byte)0, (byte)0));
            STORE.publish(POS.above(3), left);
            check(DetailLighting.throughTiles(level(), source, -65, -1, points, 2) == 12, "lit LT roof, air and dark floor");
            STORE.publish(POS.above(3), slab);
            check(DetailLighting.throughTiles(level(), source, -65, -1, points, 2) == 0, "full LT roof blocks sky");
            STORE.publish(POS.above(3), left);
            points.set(1, FullDataPointUtil.setId(points.getLong(1), stone));
            check(DetailLighting.throughTiles(level(), source, -65, -1, points, 2) == 0, "vanilla stone blocks LT opening");
            STORE.remove(POS.above(3));
        }
        var views = new ColumnRenderView[4];
        var sets = new AdjacentColumnSets();
        var data = LongArrayList.of(RenderDataPointUtil.createDataPoint(1, 0, RED, 12, 0, 0));
        try (var view = ColumnRenderView.getPooled()) {
            view.data = data; view.size = 1; view.dataOffset = 0;
            views[EDhDirection.NORTH.compassIndex] = view;
            check(DetailLighting.sideSky(STORE, -65, -63, -1, 1, views, sets) == 11, "neighbor sky from a lit air gap");
            check(DetailLighting.sideSky(STORE, -65, -64, -1, 0, views, sets) == 0, "do not shine through a solid neighbor");
            data.set(0, RenderDataPointUtil.createDataPoint(1, 0, RED, 0, 15, 0));
            check(DetailLighting.sideSky(STORE, -65, -63, -1, 1, views, sets) == 0, "block light isn't skylight");
        }
        ClassNode owner = new ClassNode();
        try (var in = FullDataToRenderDataTransformer.class.getResourceAsStream("FullDataToRenderDataTransformer.class")) {
            new ClassReader(in).accept(owner, ClassReader.SKIP_FRAMES);
        }
        var column = owner.methods.stream().filter(m -> m.name.equals("setRenderColumnView")).findFirst().orElseThrow();
        var hook = Arrays.stream(column.instructions.toArray()).filter(op -> op instanceof org.objectweb.asm.tree.MethodInsnNode call
                && call.name.equals("getSkyLight") && call.desc.equals("(J)I")).findFirst().orElseThrow();
        int index = column.instructions.indexOf(hook);
        check(column.localVariables.stream().anyMatch(v -> v.name.equals("fullDataIndex") && v.desc.equals("I")
                && column.instructions.indexOf(v.start) <= index && column.instructions.indexOf(v.end) > index), "DH sky local");
        System.out.println("LT skylight: staggered holes, coverage, neighbor and DH hook passed");
    }

    private static void sharedCache() {
        var cache = new SnapshotCache(16L << 20, key -> { throw new AssertionError("duplicate snapshots evicted"); });
        var stone = tiles("minecraft:stone", new int[]{RED}, new int[]{0,0,0,0,16,8,16});
        var red = DetailSnapshot.readTiles(stone);
        cache.put(POS.asLong(), red);
        for (int i = 1; i <= 65536; i++) {
            long key = BlockPos.asLong(-65 - i % 256, -63 + i / 65536, -1 - (i / 256) % 256);
            check(cache.put(key, DetailSnapshot.readTiles(stone)) == red, "equal geometry shares one palette entry");
        }
        var blue = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{BLUE}, new int[]{0,0,0,0,16,8,16}));
        cache.put(POS.asLong(), blue);
        check(cache.get(POS.asLong(), true) == blue && cache.get(POS.west().asLong(), true) == red, "paint not aliased");
        cache.remove(POS.asLong());
        check(cache.get(POS.asLong(), true) == null && cache.get(POS.west().asLong(), true) == red, "independent eviction");
        System.out.println("Shared cache: " + cache.stats());
        var collisions = new SnapshotCache(1 << 20, key -> { throw new AssertionError("unexpected eviction"); });
        // Include packed zero, negative heights, replacement, growth and deleted probe chains.
        for (int cycle = 0; cycle < 3; cycle++) {
            for (int i = -1024; i < 1024; i++) collisions.put(BlockPos.asLong(0, i, 0), red);
            for (int i = -1024; i < 1024; i += 2) collisions.remove(BlockPos.asLong(0, i, 0));
            for (int i = -1024; i < 1024; i++) {
                check(collisions.get(BlockPos.asLong(0, i, 0), true) == ((i & 1) == 0 ? null : red), "deleted probe chain");
            }
            for (int i = -1023; i < 1024; i += 2) collisions.remove(BlockPos.asLong(0, i, 0));
        }
    }

    // Test-only C probe. Submit the planned cells through our real model path into DH's
    // vertex writer at both parent sizes. Never install a live mixin from a test.
    private static void transition() throws Exception {
        var checkFace = ColumnModel.class.getDeclaredMethod("hasFullFace", BlockRenderSet.class, EDhDirection.class);
        checkFace.setAccessible(true);
        check(Boolean.TRUE.equals(checkFace.invoke(null, null, EDhDirection.UP)), "DH treats missing neighbor render sets as solid");
        var palette = TransitionProbe.Kind.values();
        var air = TransitionProbe.Kind.AIR;
        var lt = TransitionProbe.Kind.LT;
        var other = TransitionProbe.Kind.OTHER;
        var red = new Material("minecraft:stone", RED);
        var blue = new Material("minecraft:stone", BLUE);
        var slab = new Tiles(List.of(Box.of(0, 0, 0, 256, 128, 256, red)), red, false);
        var glass = new Tiles(List.of(Box.of(0, 0, 0, 256, 256, 256, blue)), blue, false);
        var start = new TransitionProbe.Cell(0, 0, 0, slab);
        var second = new TransitionProbe.Cell(1, 0, 0, slab);
        var afterGap = new TransitionProbe.Cell(3, 0, 0, slab);
        var painted = new Tiles(List.of(Box.of(0, 0, 0, 256, 128, 256, blue)), blue, false);
        check(TransitionProbe.mergedCost(List.of(start, second, afterGap)) == 12, "merge stops at air gap");
        check(TransitionProbe.mergedCost(List.of(start, new TransitionProbe.Cell(1, 0, 0, painted))) == 12, "merge stops at paint");
        var detailed = new Tiles(List.of(Box.of(0, 0, 0, 32, 16, 16, red), Box.of(32, 0, 0, 48, 16, 16, red),
                Box.of(48, 0, 0, 80, 16, 16, red)), red, false);
        check(TransitionProbe.simplify(detailed, 1).boxes().equals(List.of(Box.of(0, 0, 0, 80, 16, 16, red))), "tight bounds");
        var format = com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET;
        var put = LodQuadBuilder.class.getDeclaredMethod("putModelQuad", java.nio.ByteBuffer.class, BufferQuad.class);
        put.setAccessible(true);
        for (int d = 1; d <= 2; d++) {
            int width = 1 << d, edge = 64 * width;
            long section = DhSectionPos.encode((byte)(6 + d), -1, -1);
            var pos = new BlockPos(-width, -63, -width);
            var opposite = new BlockPos(-1, -62, -1);
            var snapshots = java.util.Map.of(pos.asLong(), slab, opposite.asLong(), glass);
            TransitionProbe.Mask mask;
            try (var source = FullDataSourceV2.createEmpty(DhSectionPos.encode((byte)6, -1, -1))) {
                for (int x = 64 - width; x < 64; x++) for (int z = 64 - width; z < 64; z++) {
                    var col = source.getColumnAtRelPos(x, z);
                    col.clear();
                    col.add(FullDataPointUtil.encode(x == 63 && z == 63 ? lt.ordinal() : air.ordinal(), 1, 2, (byte)0, (byte)15));
                    col.add(FullDataPointUtil.encode(x == 64 - width && z == 64 - width ? lt.ordinal() : air.ordinal(), 1, 1, (byte)0, (byte)15));
                }
                mask = new TransitionProbe.Mask(source, d, id -> palette[id]);
                var neighbor = source.getColumnAtRelPos(63, 64 - width);
                neighbor.set(0, FullDataPointUtil.setId(neighbor.getLong(0), other.ordinal()));
                var mixed = new TransitionProbe.Mask(source, d, id -> palette[id]);
                check(mixed.plan(lt, section, 63, 63, -64, 1, 3, 12, snapshots::get) == null, "no partial replacement around stone");
                neighbor.clear();
                var missing = new TransitionProbe.Mask(source, d, id -> palette[id]);
                check(missing.plan(lt, section, 63, 63, -64, 1, 3, 12, snapshots::get) == null, "unknown is not air");
            }
            check(mask.plan(other, section, 63, 63, -64, 1, 3, 12, snapshots::get) == null, "non-LT winner retains DH box");
            check(mask.plan(lt, section, 63, 63, -64, 1, 3, 11, snapshots::get) == null, "budget rejection before emission");
            check(mask.plan(lt, section, 63, 63, -64, 1, 3, 12, p -> p == pos.asLong() ? slab : null) == null, "cold lookup retains whole run");
            var plan = mask.plan(lt, section, 63, 63, -64, 1, 3, 12, snapshots::get);
            check(plan != null && plan.cells().size() == 2 && plan.maxQuads() == 12, "safe run survives leaf close");
            var constructor = LodQuadBuilder.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            var builder = constructor.newInstance();
            field("doTransparency").setBoolean(builder, true);
            field("vertexFormat").set(builder, format);
            for (var cell : plan.cells()) {
                int x = cell.x() - edge, z = cell.z() - edge;
                var world = new BlockPos(x, cell.y() - 64, z);
                check(cell.tiles().equals(snapshots.get(world.asLong())), "absolute lookup matches parent-local offset");
                STORE.publish(world, cell.tiles());
                DetailRenderer.drawRun(builder, level(), true, true, true, (short)cell.x(), (short)cell.y(), (short)cell.z(),
                        (short)1, x, z, -1, (byte)1, (byte)15, (byte)0, 1, 1, (m, l, textures) -> {
                            int[] colors = new int[6];
                            Arrays.fill(colors, -1);
                            return new DetailMaterials.Surface(null, (byte)1, new short[]{1,2,3,4,5,6}, colors, 0);
                        }, null, null);
                STORE.remove(world);
            }
            for (boolean transparent : new boolean[]{false, true}) {
                var quads = (List<?>)field(transparent ? "transparentModelQuads" : "opaqueModelQuads").get(builder);
                check(quads.size() == 6, "one cube per occupied child, no geometry at air");
                int maxX = 0, maxZ = 0, maxY = 0;
                for (var q : quads) {
                    var buf = java.nio.ByteBuffer.allocate(4 * format.bytesPerVertex);
                    put.invoke(builder, buf, q);
                    for (int i = 0; i < 4; i++) {
                        int offset = i * format.bytesPerVertex;
                        check(buf.getInt(offset + 8) == Integer.rotateLeft(transparent ? BLUE : RED, 8), "transition paint");
                        maxX = Math.max(maxX, buf.getShort(offset));
                        maxZ = Math.max(maxZ, buf.getShort(offset + 4));
                        maxY = Math.max(maxY, buf.getShort(offset + 2) * 256 + (buf.get(offset + 17) & 255));
                    }
                }
                int expected = transparent ? edge : edge - width + 1;
                check(maxX == expected && maxZ == expected && maxY == (transparent ? 768 : 384), "parent edge and fractional Y");
            }
        }
        // A flat-color rectangle can span several whole blocks. DH must not clamp its
        // coordinates to a single block, or the proposed cross-cell merge will crack.
        var constructor = LodQuadBuilder.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var builder = constructor.newInstance();
        field("vertexFormat").set(builder, format);
        float[] xs = {0, 0, 4, 4}, zs = {0, 2, 2, 0}, ys = {.5f, .5f, .5f, .5f};
        var rect = new com.seibel.distanthorizons.core.dataObjects.render.textures.DhBlockModelQuad(xs, ys, zs,
                new float[4], new float[4], BlockFaceTexture.createSolidColor(-1), null, false, null, true);
        builder.addModelQuad(rect, (short)252, (short)3, (short)254, 0, 0, 0, RED, (short)0, (byte)1, (byte)15, (byte)0, false);
        var buf = java.nio.ByteBuffer.allocate(4 * format.bytesPerVertex);
        put.invoke(builder, buf, ((List<?>)field("opaqueModelQuads").get(builder)).getFirst());
        for (int i = 0; i < 4; i++) {
            int offset = i * format.bytesPerVertex;
            check(buf.getShort(offset) == 252 + xs[i] && buf.getShort(offset + 4) == 254 + zs[i]
                    && (buf.get(offset + 17) & 255) == 128, "merged rectangle spans multiple blocks");
        }
        System.out.println("Transition probe: D1/D2 child masks, mixed/cold fallback, CPU vertices, paint and boundaries passed");
    }

    private static void diagnostics() throws Exception {
        var tag = tiles("minecraft:stone", new int[]{0,0,0,0,16,8,16});
        var exact = DetailSnapshot.readTiles(tag);
        STORE.publish(POS, exact);
        STORE.publish(POS.above(), new Tiles(exact.boxes(), exact.representative(), true));
        var quads = draw(true, 3, false);
        check(quads.size() == 18, "diagnostic model count");
        for (var q : quads) {
            int expected = switch (q.y) { case 1 -> 0xff25ef78; case 2 -> 0xffffae00; default -> 0xffff3020; };
            check(q.color == expected && q.textureTileId == 0, "diagnostic color for " + q.y);
        }
        var state = (IBlockStateWrapper)Proxy.newProxyInstance(DetailSmoke.class.getClassLoader(),
                new Class[]{IBlockStateWrapper.class}, (p, m, args) -> "littletiles:tiles");
        var event = new com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockColorOverrideEvent.EventParam();
        event.update(level(), null, state, null, 0, 0, 0, POS.getX(), POS.getY(), POS.getZ());
        DetailMaterials.representativeColor(event);
        check(event.getColorAsInt() == 0xff2de1ff, "DH model-disabled column");
        ModConfigs.dhDebug = ModConfigs.DebugMode.PENDING;
        check(ModConfigs.Session.debug() == ModConfigs.DebugMode.ALL, "config edit does not recolor live meshes");
        ModConfigs.Session.beginClientWorld();
        check(ModConfigs.Session.debug() == ModConfigs.DebugMode.PENDING, "pending-only takes priority on rejoin");
        var dir = Files.createTempDirectory(java.nio.file.Path.of("."), "pending-smoke-");
        var file = dir.resolve("test.db");
        var wait = new java.util.concurrent.CompletableFuture<Void>();
        var scan = new java.util.concurrent.CountDownLatch(1);
        STORE.open(file, (chunk, visitor) -> { scan.countDown(); return wait; });
        var pending = draw(true, 3, false);
        check(scan.await(5, TimeUnit.SECONDS), "waiting for saved data");
        for (var q : pending) {
            if (q.y == 3) check(q.color == 0xffc040ff && q.textureTileId == 0, "pending alone is magenta");
            else check(q.color == -1 && q.textureTileId > 0, "exact and reduced preserve textures");
        }
        STORE.drain(k -> {});
        wait.complete(null);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (STORE.reading(POS.asLong()) && System.nanoTime() < until) Thread.sleep(5);
        var repairs = new java.util.HashSet<Long>();
        synchronized (STORE) { STORE.drain(repairs::add); }
        check(repairs.contains(DhSectionPos.encode((byte)6, -2, -1)), "empty completion clears pending mesh");
        check(draw(true, 3, false).stream().noneMatch(q -> q.color == 0xffc040ff), "known absence is not pending");
        STORE.close().get(10, TimeUnit.SECONDS);
        Files.delete(file);
        Files.delete(dir);
        ModConfigs.dhDebug = ModConfigs.DebugMode.OFF;
        ModConfigs.Session.beginClientWorld();
        check(ModConfigs.Session.debug() == ModConfigs.DebugMode.OFF, "normal colors on rejoin");
        var red = DetailSnapshot.readTiles(tiles("minecraft:stone", new int[]{RED}, new int[]{0,0,0,0,16,8,16}));
        STORE.publish(POS, red);
        // The previous model read earned this chunk a second chance on the eviction clock.
        for (int i = 1; i <= 82000 && STORE.contains(POS.asLong()); i++) STORE.publish(POS.east(i * 16), exact);
        check(!STORE.contains(POS.asLong()), "evict model for preview rendering");
        var preview = draw(true, 2, false);
        check(preview.size() == 12 && preview.stream().allMatch(q -> q.textureTileId > 0 && q.color == (q.y == 1 ? RED : -1)),
                "evicted stacked cells keep separate material and paint");
        STORE.remove(POS);
        check(STORE.preview(POS.asLong()) == null, "deletion clears stale preview");
        System.out.println("Detail diagnostics passed: exact, approximate, missing, DH cube, rejoin, pending-only, painted preview");
    }

    public static void main(String[] args) throws Exception {
        if (ModConfigs.Session.debug() == ModConfigs.DebugMode.ALL) {
            diagnostics();
            return;
        }
        var loopback = java.net.InetAddress.getByAddress("SaltyFish", new byte[]{127, 0, 0, 1});
        var remote = new java.net.InetSocketAddress(loopback, 25563);
        check(com.deepseasaltyfish.BeLodCompat.dh.util.WorldPathUtil.serverKey(null, remote).equals("127.0.0.1_25563"),
                "cached reverse name cannot split multiplayer cache");
        check(com.deepseasaltyfish.BeLodCompat.dh.util.WorldPathUtil.serverKey("127.0.0.1:25563", remote).equals("127.0.0.1_25563"),
                "use configured address");
        check(com.deepseasaltyfish.BeLodCompat.dh.util.WorldPathUtil.serverKey("Play.Example.org", remote).equals("play.example.org_25565"),
                "virtual host survives a different SRV endpoint");
        if (Boolean.getBoolean("belod.checkLiveFormat")) liveFormat();
        foliage();
        textureAlpha();
        skylight();
        sharedCache();
        previewIndex();
        colorReads();
        repairOrder();
        zoomWindow();
        transition();
        chunkStorage();
        scanBurst();
        savedChunk();
        persistence(transformed());
        writeBurst(transformed());
        textureHook();
        check(DetailMaterials.missingSprite(BlockFaceTexture.createErrorGridTexture())
                && !DetailMaterials.missingSprite(BlockFaceTexture.createTexture(2, 2, new int[]{RED, BLUE, BLUE, RED})),
                "only filter DH's actual error grid");
        reduction();
        var target = Arrays.stream(ColumnModel.class.getDeclaredMethods()).filter(m -> m.getName().equals("addModelQuadsToBuilder")).findFirst().orElseThrow();
        var mixin = Class.forName("com.deepseasaltyfish.BeLodCompat.dh.mixin.render.MixinColumnModel");
        var handler = Arrays.stream(mixin.getDeclaredMethods()).filter(m -> m.getName().equals("belod$draw")).findFirst().orElseThrow();
        check(handler.getParameterCount() == target.getParameterCount() + 1 && Arrays.equals(target.getParameterTypes(),
                Arrays.copyOf(handler.getParameterTypes(), target.getParameterCount())), "DH mixin descriptor");
        marker("littletiles:tiles_STATE_{waterlogged:false}", 119);
        marker("immersiverailroading:block_rail_gag", 137);
        int[] red = {RED};
        var tag = tiles("minecraft:oak_log[axis=x]", red, new int[]{77,0,0,0,16,8,16},
                new int[]{BLUE}, new int[]{77,0,8,0,2,16,2}, new int[]{0}, new int[]{0,4,8,0,6,16,16});
        var child = tiles("minecraft:stone", new int[]{-1}, new int[]{0,8,8,8,10,16,10});
        var children = new ListTag();
        children.add(child.getCompound("content"));
        tag.getCompound("content").put("children", children);
        for (int grid : new int[]{16, 32, 64, 256}) {
            if (grid != 16) tag.putInt("grid", grid);
            Tiles t = DetailSnapshot.readTiles(tag);
            check(t.boxes().size() == 3 && t.representative().state().endsWith("[axis=x]"), "colors/children");
            check(t.boxes().getFirst().max(1) == 8 * 256 / grid, "grid");
            for (BoxFace face : BoxFace.ALL) check(face.quad(t.boxes().getFirst()).shadeDirection == face.direction, "normal " + face);
        }
        tag.remove("grid");
        STORE.capture(POS, tag, true, false);
        red[0] = -1;
        STORE.capture(POS, new CompoundTag(), true, false);
        STORE.capture(POS.above(2), child, true, false);
        STORE.capture(POS.above(3), tiles("minecraft:stone"), true, false);
        var opaque = draw(true, 4, false);
        var alpha = draw(true, 4, true);
        check(opaque.size() == 24 && alpha.size() == 6, "mixed run: " + opaque.size() + "/" + alpha.size());
        check(opaque.stream().filter(q -> q.y == 1 && q.color == RED).count() == 6, "red snapshot");
        check(opaque.stream().filter(q -> q.y == 2 && q.color == 0xff123456).count() == 6, "missing cell");
        check(opaque.stream().filter(q -> q.y == 3 && q.color == -1).count() == 6, "white child");
        check(alpha.stream().allMatch(q -> q.y == 1 && q.color == BLUE && q.textureTileId > 0), "blue alpha");
        var dense = new int[ModConfigs.Session.MAX_BOXES + 2][];
        dense[0] = new int[]{RED};
        Arrays.fill(dense, 1, dense.length, new int[]{0,0,0,0,1,1,1});
        var coarse = DetailSnapshot.readTiles(tiles("minecraft:stone", dense));
        check(!coarse.approximate() && coarse.boxes().size() == 1, "duplicate boxes");
        var halves = tiles("minecraft:stone", new int[]{RED}, new int[]{0,0,0,0,8,16,16}, new int[]{0,8,0,0,16,16,16});
        STORE.capture(POS, halves, true, false);
        check(draw(true, 1, false).size() == 10, "covered interior faces");
        distanceTiers();
        STORE.remove(POS);
        var gag = rail(.375f, null);
        var parent = new CompoundTag();
        parent.putInt("X", 1);
        gag.getCompound("instanceData").put("parent", parent);
        STORE.capture(POS, gag, false, false);
        var data = (Rail)STORE.get(-65, -63, -1);
        check(data.top() == 96 && data.parent().equals(POS.east()), "gag position and height");
        STORE.bed(data, -65, -1);
        STORE.drain(k -> {});
        var main = rail(.5f, "minecraft:gravel");
        var replaced = new CompoundTag();
        replaced.putFloat("height", .125f);
        main.getCompound("instanceData").put("replaced", replaced);
        STORE.capture(POS.east(), main, false, true);
        check(STORE.bed(data, -65, -1).state().equals("minecraft:gravel"), "late parent");
        var reloads = new java.util.HashSet<Long>();
        STORE.drain(reloads::add);
        check(reloads.contains(DhSectionPos.encode((byte)6, -2, -1)), "negative section refresh");
        check(((Rail)STORE.get(-64, -63, -1)).top() == 32, "replaced height");
        check(Rail.read(rail(0, null), POS, true, null).top() == 1, "zero bed");
        check(Rail.read(rail(-.25f, null), POS, true, null).bottom() == 64, "inverted bed");
        var emptyBed = rail(.125f, null);
        var update = new CompoundTag();
        update.put("renderBed", new CompoundTag());
        emptyBed.put("umcUpdate", update);
        check(STORE.bed(Rail.read(emptyBed, POS, true, null), -65, -1) == null, "empty UMC stack");
        var bed = draw(false, 1, false);
        check(bed.size() == 6 && bed.stream().filter(q -> q.direction == BoxFace.EAST.direction)
                .allMatch(q -> q.modelQuad.cornerPositions[1] == 32), "exposed rail side");
        STORE.capture(POS.east(), rail(.375f, "minecraft:gravel"), false, true);
        check(draw(false, 1, false).size() == 5, "flush rail sides");
        STORE.remove(POS);
        STORE.remove(POS.east());
        STORE.drain(k -> {});
        boxTextures();
        System.out.println("Detail smoke passed: SQLite, color/model promotion, preview index, FIFO repair, transforms, DH hooks, coarse textures, markers, grids, winding, merged runs, ARGB, reduction, rails and refresh");
    }
}

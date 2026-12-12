package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockModelOverrideEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.BufferQuad;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnModel;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnRenderBufferBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockFaceTexture;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.AdjacentColumnSets;
import com.seibel.distanthorizons.core.dataObjects.transformers.FullDataToRenderDataTransformer;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;

import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

/** No game, assets or world necessary. Uses real DH quads and builder; substitutes the level and atlas. */
public final class DetailSmoke {
    private static final String DIMENSION = "minecraft:overworld";
    private static final int RED = 0xffff0000, BLUE = 0x800000ff;
    private static final BlockPos POS = new BlockPos(-65, -63, -1);
    private static final DetailStore STORE;
    static {
        ModConfigs.detailDebugColors = Boolean.getBoolean("belod.checkDiagnostics");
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

    @SuppressWarnings("unchecked")
    private static List<BufferQuad> draw(boolean lt, int height, boolean transparent) throws Exception {
        var constructor = LodQuadBuilder.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var builder = constructor.newInstance();
        field("doTransparency").setBoolean(builder, true);
        DetailRenderer.drawRun(builder, level(), lt, true, true, (short)63, (short)1, (short)63, (short)height,
                POS.getX(), POS.getZ(), 0xff123456, (byte)0, (byte)15, (byte)0, 1, 1, (m, l, textures) -> {
                    int[] base = new int[6];
                    Arrays.fill(base, -1);
                    return new DetailMaterials.Surface(null, (byte)1, new short[]{1, 2, 3, 4, 5, 6}, base, 0);
                }, null, null);
        return (List<BufferQuad>)field(transparent ? "transparentModelQuads" : "opaqueModelQuads").get(builder);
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
        }
        tiny.close().get(10, TimeUnit.SECONDS);
        Files.delete(file);
        Files.delete(dir);
    }

    private static void awaitSnapshot(DetailStore store, Tiles expected) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (store.get(-65, -63, -1) == null && System.nanoTime() < until) Thread.sleep(10);
        check(expected.equals(store.get(-65, -63, -1)), "asynchronous database read");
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
        System.out.println("Detail diagnostics passed: exact, approximate, missing, DH cube");
    }

    public static void main(String[] args) throws Exception {
        if (ModConfigs.Session.DEBUG_COLORS) {
            diagnostics();
            return;
        }
        if (Boolean.getBoolean("belod.checkLiveFormat")) liveFormat();
        skylight();
        sharedCache();
        chunkStorage();
        scanBurst();
        savedChunk();
        persistence(transformed());
        textureHook();
        check(DetailMaterials.missingSprite(BlockFaceTexture.createErrorGridTexture())
                && !DetailMaterials.missingSprite(BlockFaceTexture.createTexture(2, 2, new int[]{RED, BLUE, BLUE, RED})),
                "only filter DH's actual error grid");
        reduction();
        var target = Arrays.stream(ColumnModel.class.getDeclaredMethods()).filter(m -> m.getName().equals("addModelQuadsToBuilder")).findFirst().orElseThrow();
        var mixin = Class.forName("com.deepseasaltyfish.BeLodCompat.chunk.mixins.client.MixinColumnModel");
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
        System.out.println("Detail smoke passed: SQLite, transforms, DH hooks, coarse textures, markers, grids, winding, merged runs, ARGB, reduction, rails and refresh");
    }
}

package com.deepseasaltyfish.BeLodCompat.voxy.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs.VoxyDebug;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.detail.LiveTileReader;
import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;
import com.deepseasaltyfish.BeLodCompat.voxy.detail.LittleTilesProvider.TileModel;
import me.cortex.voxy.api.SectionModelProvider;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;

import java.io.*;
import java.util.HashSet;
import java.util.List;

/** CPU-only. Optional replay input: big-endian int length followed by one SnapshotCodec payload. */
public final class VoxySmoke {
    private static final LittleTilesProvider PROVIDER = new LittleTilesProvider();
    private static final Material PAINT = new Material("minecraft:stone", 0x7f3366aa);

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static int verify(SectionModelProvider.Model model) throws IOException {
        var restored = PROVIDER.decode(model.encode());
        var materials = new HashSet<SectionModelProvider.Material>();
        restored.materials(materials::add);
        int[] count = {0};
        restored.emit((m, face, x, y, z, u, v) -> {
            check(materials.contains(m), "undeclared material");
            check(x >= 0 && x <= 1 && y >= 0 && y <= 1 && z >= 0 && z <= 1, "position");
            check(u >= 0 && u <= 1 && v >= 0 && v <= 1, "UV");
            count[0]++;
        });
        check(count[0] % 4 == 0, "partial quad");
        return count[0] / 4;
    }

    private static void beds() throws IOException {
        var pos = new net.minecraft.core.BlockPos(-17, -5, 32);
        Rail raw = Rail.ofHeight(0.25f, "", pos);
        var beds = new RailBedProvider(be -> raw);
        check(!beds.nativeLod(), "no voxel simplification for beds");
        var saved = beds.capture(null).encode();
        var child = beds.decode(saved);
        check(pos.equals(child.dependency()), "parent across sections");
        var gravel = beds.decode(SnapshotCodec.encode(Rail.ofHeight(-0.75f, "minecraft:gravel", null)));
        var air = beds.decode(SnapshotCodec.encode(Rail.ofHeight(1, "minecraft:air", null)));
        var resolved = child.resolve(gravel);
        check(java.util.Arrays.equals(saved, resolved.encode()), "resolved material leaked into raw data");
        checkBed(child, Blocks.SOUL_SAND, 0f, .25f);
        checkBed(resolved, Blocks.GRAVEL, 0f, .25f);
        checkBed(gravel, Blocks.GRAVEL, .75f, 1f);
        checkBed(beds.decode(SnapshotCodec.encode(Rail.ofHeight(0, "minecraft:gravel", null))), Blocks.GRAVEL, 0, 1/256f);
        checkBed(beds.decode(SnapshotCodec.encode(Rail.ofHeight(-1, "minecraft:gravel", null))), Blocks.GRAVEL, 255/256f, 1);
        var empty = child.resolve(air);
        empty.materials(m -> { throw new AssertionError("air material"); });
        empty.emit((m, face, x, y, z, u, v) -> { throw new AssertionError("air mesh"); });
        byte[] local = SnapshotCodec.encode(Rail.ofHeight(.25f, "minecraft:stone", pos));
        check(beds.decode(local).dependency() == null, "known material not dependent");
        try {
            ModConfigs.getIrDataFromParentDirectly = true;
            checkBed(beds.decode(local).resolve(gravel), Blocks.GRAVEL, 0, .25f);
            ModConfigs.replaceIrIfAir = true;
            checkBed(beds.decode(air.encode()), Blocks.SOUL_SAND, 0, 1);
            ModConfigs.overrideIrRailBlock = true;
            checkBed(beds.decode(local), Blocks.SOUL_SAND, 0, .25f);
            check(java.util.Arrays.equals(local, beds.decode(local).encode()), "display override persisted");
        } finally {
            ModConfigs.getIrDataFromParentDirectly = ModConfigs.replaceIrIfAir = ModConfigs.overrideIrRailBlock = false;
        }
        System.out.println("Neo Voxy beds passed: 1/256, inverted beds, UVs, parent replay, air and overrides");
    }

    private static void checkBed(SectionModelProvider.Model bed, net.minecraft.world.level.block.Block block, float bottom, float top) {
        var materials = new HashSet<SectionModelProvider.Material>();
        bed.materials(materials::add);
        int[] count = {0};
        bed.emit((m, face, x, y, z, u, v) -> {
            check(m.state().is(block) && materials.contains(m), "bed material");
            check(y == bottom || y == top, "bed height");
            switch (face) {
                case UP -> check(y == top, "top");
                case DOWN -> check(y == bottom, "bottom");
                default -> check(v == 1 - y, "cropped side UV");
            }
            count[0]++;
        });
        check(count[0] == 24, "bed faces");
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        Bootstrap.bootStrap();
        beds();
        new LiveTileReader(); // Resolve the actual LT and CreativeCore accessors.
        var a = Box.of(0, 0, 0, 7, 256, 256, PAINT);
        var b = Box.of(7, 0, 0, 256, 256, 256, PAINT);
        var thin = new TileModel(new Tiles(List.of(a), PAINT, false));
        check(verify(thin) == 6, "thin box");
        check(thin.coarseMaterial().argb() == PAINT.argb(), "representative paint");
        byte[] real = thin.encode();
        PROVIDER.beginSession(256, VoxyDebug.ALL);
        check(PROVIDER.detailDistance() == 256, "custom detail distance");
        check(PROVIDER.decode(real).coarseMaterial().argb() == 0xff408aff, "shell marker");
        var exact = PROVIDER.decode(real);
        exact.materials(m -> check(m.argb() == 0xff25ef78, "exact marker"));
        var reduced = PROVIDER.decode(new TileModel(new Tiles(List.of(a), PAINT, true)).encode());
        reduced.materials(m -> check(m.argb() == 0xffffae00, "reduced marker"));
        check(java.util.Arrays.equals(real, exact.encode()), "diagnostics must not alter disk payload");
        PROVIDER.beginSession(0, VoxyDebug.OFF);
        check(PROVIDER.detailDistance() == 0, "native distance levels");
        check(PROVIDER.decode(real).coarseMaterial().argb() == PAINT.argb(), "normal shell after rejoin");
        thin.emit((m, face, x, y, z, u, v) -> {
            check(m.argb() == PAINT.argb() && !m.tint(), "alpha / paint");
            check(x == 0 || x == 7 / 256f, "lost sub-voxel edge");
        });
        check(verify(new TileModel(new Tiles(List.of(a, b), PAINT, false))) == 10, "internal faces");
        check(verify(new TileModel(new Tiles(List.of(), null, false))) == 0, "empty model");
        var leaves = new Material("minecraft:oak_leaves[persistent=true]", -1);
        var leaf = new TileModel(new Tiles(List.of(Box.of(0, 0, 0, 256, 256, 256, leaves)), leaves, false));
        leaf.materials(m -> check(m.tint() && m.state().is(Blocks.OAK_LEAVES)
                && m.state().getValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT), "leaf tint / state"));
        for (int delta : new int[]{0xfff0fff0, 0xffe0ffe0}) {
            var builder = new TileBuilder(16);
            builder.addArray(PAINT, new int[]{0,0,0,16,16,16,0x80000012,delta}, 0);
            var tiles = builder.build();
            check(!tiles.approximate() && verify(new TileModel(tiles)) == 8, "wedge triangles");
        }
        try {
            PROVIDER.decode(SnapshotCodec.encode(new Rail(0, 64, "minecraft:stone", null)));
            throw new AssertionError("accepted rail");
        } catch (IOException expected) { /* not an LT payload */ }
        long total = 0, faces = 0;
        if (args.length > 0) try (var in = new DataInputStream(new BufferedInputStream(new FileInputStream(args[0])))) {
            while (in.available() > 0) {
                int size = in.readInt();
                check(size > 0 && size <= SnapshotCodec.MAX_BYTES, "invalid sample");
                faces += verify(PROVIDER.decode(in.readNBytes(size)));
                total++;
            }
        }
        System.out.println("Neo Voxy smoke passed: UV, alpha, foliage, shared faces, thin boxes, slopes, clipped caps; replay models=" + total + ", quads=" + faces);
    }
}

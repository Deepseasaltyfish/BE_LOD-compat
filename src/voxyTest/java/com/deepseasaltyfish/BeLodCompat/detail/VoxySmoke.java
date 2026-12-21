package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs.VoxyDebug;
import com.deepseasaltyfish.BeLodCompat.detail.LittleTilesProvider.TileModel;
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

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        Bootstrap.bootStrap();
        com.deepseasaltyfish.BeLodCompat.config.ConfigSmoke.run();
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

package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Tiles;
import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;
import com.deepseasaltyfish.BeLodCompat.dh.detail.TransitionProbe.Kind;
import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.seibel.distanthorizons.api.enums.config.EDhApiDataCompressionMode;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.sql.dto.FullDataSourceV2DTO;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import com.seibel.distanthorizons.core.util.objects.dataStreams.DhDataInputStream;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.Collections;

/** Offline only. Inputs must be closed, checkpointed copies of DH 3.4.1 and the detail DB.
 * Counts full-data intervals, not frames or post-reduction DH render points. */
public final class TransitionReplay {
    private record Section(FullDataSourceV2 data, Kind[] palette) implements AutoCloseable {
        public void close() { data.close(); }
        Kind kind(long point) { return palette[FullDataPointUtil.getId(point)]; }
    }

    private static Section read(PreparedStatement load, int detail, int x, int z) throws Exception {
        load.setInt(1, detail); load.setInt(2, x); load.setInt(3, z);
        try (var row = load.executeQuery(); var dto = FullDataSourceV2DTO.CreateEmptyDataSourceForDecoding()) {
            if (!row.next()) return null;
            dto.pos = DhSectionPos.encode((byte)(6 + detail), x, z);
            dto.compressionModeValue = row.getByte("CompressionMode");
            dto.dataFormatVersion = row.getByte("DataFormatVersion");
            if (dto.dataFormatVersion != 3) throw new IllegalArgumentException("Expected DH format 3");
            dto.compressedDataByteArray = ByteArrayList.wrap(row.getBytes("Data"));
            dto.compressedNorthAdjDataByteArray = ByteArrayList.wrap(row.getBytes("NorthAdjData"));
            dto.compressedSouthAdjDataByteArray = ByteArrayList.wrap(row.getBytes("SouthAdjData"));
            dto.compressedEastAdjDataByteArray = ByteArrayList.wrap(row.getBytes("EastAdjData"));
            dto.compressedWestAdjDataByteArray = ByteArrayList.wrap(row.getBytes("WestAdjData"));
            dto.compressedColumnGenStepByteArray = ByteArrayList.wrap(row.getBytes("ColumnGenerationStep"));
            dto.compressedWorldCompressionModeByteArray = ByteArrayList.wrap(row.getBytes("ColumnWorldCompressionMode"));
            var mode = EDhApiDataCompressionMode.getFromValue(dto.compressionModeValue);
            try (var pool = FullDataSourceV2DTO.ARRAY_LIST_POOL.checkoutByteArrays(1);
                 var in = DhDataInputStream.create(row.getBytes("Mapping"), mode, pool)) {
                var palette = new Kind[in.readInt()];
                for (int i = 0; i < palette.length; i++) {
                    String name = in.readUTF();
                    int split = name.indexOf("_DH-BSW_");
                    if (split < 0) throw new IllegalArgumentException("Unknown DH mapping format");
                    String state = name.substring(split + "_DH-BSW_".length());
                    palette[i] = state.equals("AIR") ? Kind.AIR : BlockDataUtil.isLtState(state)
                            && !state.contains("waterlogged:true") ? Kind.LT : Kind.OTHER;
                }
                return new Section(dto.createUnitTestDataSource(), palette);
            }
        }
    }

    private final ArrayList<Integer> sectionCosts = new ArrayList<>();
    private final ArrayList<Integer> mergedCosts = new ArrayList<>();
    private final ArrayList<TransitionProbe.Cell> pending = new ArrayList<>();
    private long fineLT, matched, parentLT, pure, mixed, lost, intervals, accepted, represented, original, reduced;
    private long maskTime, leafCount;

    private int leaf(Section parent, Section fine, SnapshotTable db, int d, int minY) throws Exception {
        int x0 = DhSectionPos.getMinCornerBlockX(fine.data.getPos());
        int z0 = DhSectionPos.getMinCornerBlockZ(fine.data.getPos());
        var tiles = new Long2ObjectOpenHashMap<Tiles>();
        for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) {
            db.read(ChunkPos.asLong((x0 >> 4) + x, (z0 >> 4) + z), (pos, bytes) -> {
                try {
                    if (SnapshotCodec.decode(bytes) instanceof Tiles t) tiles.put(pos.longValue(), t);
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            });
        }
        long start = System.nanoTime();
        var mask = new TransitionProbe.Mask(fine.data, d, id -> fine.palette[id]);
        maskTime += System.nanoTime() - start;
        leafCount++;
        long section = parent.data.getPos();
        int relX = (x0 - DhSectionPos.getMinCornerBlockX(section)) >> d;
        int relZ = (z0 - DhSectionPos.getMinCornerBlockZ(section)) >> d;
        for (int x = 0; x < 64; x++) for (int z = 0; z < 64; z++) {
            var col = fine.data.getColumnAtRelPos(x, z);
            var coarse = parent.data.getColumnAtRelPos(relX + (x >> d), relZ + (z >> d));
            for (int i = 0; i < col.size(); i++) {
                long p = col.getLong(i);
                if (fine.kind(p) != Kind.LT) continue;
                int bottom = FullDataPointUtil.getBottomY(p);
                for (int y = bottom; y < bottom + FullDataPointUtil.getHeight(p); y++) {
                    fineLT++;
                    if (tiles.containsKey(BlockPos.asLong(x0 + x, minY + y, z0 + z))) matched++;
                    boolean retained = false;
                    for (int j = 0; j < coarse.size(); j++) {
                        long q = coarse.getLong(j);
                        int offset = y - FullDataPointUtil.getBottomY(q);
                        if (offset >= 0 && offset < FullDataPointUtil.getHeight(q)) {
                            retained = parent.kind(q) == Kind.LT;
                            break;
                        }
                    }
                    if (!retained) lost++;
                }
            }
        }
        int cost = 0;
        for (int x = relX; x < relX + (64 >> d); x++) for (int z = relZ; z < relZ + (64 >> d); z++) {
            var col = parent.data.getColumnAtRelPos(x, z);
            for (int i = 0; i < col.size(); i++) {
                long p = col.getLong(i);
                if (parent.kind(p) != Kind.LT || FullDataPointUtil.getHeight(p) == 0) continue;
                intervals++;
                int bottom = FullDataPointUtil.getBottomY(p), top = bottom + FullDataPointUtil.getHeight(p);
                for (int y = bottom; y < top; y++) {
                    parentLT++;
                    if (mask.bits(x << d, y, z << d) != 0) pure++; else mixed++;
                }
                var plan = mask.plan(Kind.LT, section, x, z, minY, bottom, top, 512, tiles::get);
                if (plan == null) continue;
                accepted++;
                represented += plan.cells().size();
                pending.addAll(plan.cells());
                cost += plan.maxQuads();
                for (var cell : plan.cells()) {
                    int wx = DhSectionPos.getMinCornerBlockX(section) + cell.x();
                    int wz = DhSectionPos.getMinCornerBlockZ(section) + cell.z();
                    var exact = tiles.get(BlockPos.asLong(wx, cell.y() + minY, wz));
                    original += TransitionProbe.cost(exact);
                    if (cell.tiles() != exact) reduced++;
                }
            }
        }
        return cost;
    }

    private void run(PreparedStatement query, SnapshotTable db, int detail, int x, int z, int size, int minY) throws Exception {
        int scale = 1 << detail;
        for (int px = x; px < x + size; px += 64 * scale) for (int pz = z; pz < z + size; pz += 64 * scale) {
            try (var parent = read(query, detail, px >> (6 + detail), pz >> (6 + detail))) {
                if (parent == null) continue;
                int cost = 0;
                for (int dx = 0; dx < scale; dx++) for (int dz = 0; dz < scale; dz++) {
                    try (var fine = read(query, 0, (px >> 6) + dx, (pz >> 6) + dz)) {
                        if (fine != null) cost += leaf(parent, fine, db, detail, minY);
                    }
                }
                if (cost > 0) {
                    sectionCosts.add(cost);
                    mergedCosts.add(TransitionProbe.mergedCost(pending));
                    pending.clear();
                }
            }
        }
        Collections.sort(sectionCosts);
        Collections.sort(mergedCosts);
        System.out.printf("D%d fine=%d matched=%d lost=%d parentSlices=%d pure=%d mixedOrUnknown=%d intervals=%d accepted=%d positions=%d reduced=%d%n",
                detail, fineLT, matched, lost, parentLT, pure, mixed, intervals, accepted, represented, reduced);
        if (!sectionCosts.isEmpty()) System.out.printf("D%d estimatedQuads=%d -> %d activeSections=%d p95=%d max=%d masks=%d maskMs=%.1f%n",
                detail, original, sectionCosts.stream().mapToLong(Integer::longValue).sum(), sectionCosts.size(),
                sectionCosts.get((sectionCosts.size() - 1) * 95 / 100), sectionCosts.getLast(), leafCount, maskTime / 1e6);
        if (!mergedCosts.isEmpty()) System.out.printf("D%d flatColorMergeEstimate=%d p95=%d max=%d%n", detail,
                mergedCosts.stream().mapToLong(Integer::longValue).sum(),
                mergedCosts.get((mergedCosts.size() - 1) * 95 / 100), mergedCosts.getLast());
    }

    private static Connection copy(String path) throws Exception {
        var file = Path.of(path).toRealPath();
        return DriverManager.getConnection("jdbc:dh_sqlite:" + file.toUri().toASCIIString() + "?mode=ro&immutable=1");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 6) throw new IllegalArgumentException("DH-copy detail-copy minBlockX minBlockZ width worldMinY");
        int x = Integer.parseInt(args[2]), z = Integer.parseInt(args[3]), size = Integer.parseInt(args[4]);
        if (((x | z | size) & 255) != 0 || size <= 0 || x > Integer.MAX_VALUE - size || z > Integer.MAX_VALUE - size) throw new IllegalArgumentException("Use 256-aligned block coordinates");
        Class.forName("dh_sqlite.JDBC");
        try (var dh = copy(args[0]); var detail = copy(args[1]);
             var query = dh.prepareStatement("SELECT * FROM FullData WHERE DetailLevel=? AND PosX=? AND PosZ=?");
             var table = new SnapshotTable(detail)) {
            for (int d = 1; d <= 2; d++) new TransitionReplay().run(query, table, d, x, z, size, Integer.parseInt(args[5]));
        }
    }
}
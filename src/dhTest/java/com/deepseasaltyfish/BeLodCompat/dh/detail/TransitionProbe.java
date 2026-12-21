package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Box;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Tiles;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.detail.Tilt;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.FullDataPointUtil;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.LongFunction;

/** Offline experiment, not a runtime hook. Only replace an entire DH run or none of it. */
final class TransitionProbe {
    enum Kind { AIR, LT, OTHER }
    record Cell(int x, int y, int z, Tiles tiles) {}
    record Plan(List<Cell> cells, int maxQuads) {}

    // One leaf covers 64x64 world blocks. Aligned 2x2 and 4x4 cells never straddle leaves.
    // Retain only LT-containing slices, not the pooled DH source or a dense 3D grid.
    static final class Mask {
        final long leaf;
        final int detail;
        final Int2IntOpenHashMap slices = new Int2IntOpenHashMap();

        Mask(FullDataSourceV2 source, int detail, IntFunction<Kind> palette) {
            if (source.getDataDetailLevel() != 0 || (detail != 1 && detail != 2)) throw new IllegalArgumentException();
            this.leaf = source.getPos();
            this.detail = detail;
            int width = 1 << detail;
            for (int x = 0; x < 64; x += width) for (int z = 0; z < 64; z += width) {
                // Seed from actual LT intervals. Only touch their Y ranges when checking siblings.
                int first = 4096, end = 0;
                for (int dx = 0; dx < width; dx++) for (int dz = 0; dz < width; dz++) {
                    var col = source.getColumnAtRelPos(x + dx, z + dz);
                    for (int i = 0; i < col.size(); i++) {
                        long p = col.getLong(i);
                        if (FullDataPointUtil.getHeight(p) == 0 || palette.apply(FullDataPointUtil.getId(p)) != Kind.LT) continue;
                        int y = FullDataPointUtil.getBottomY(p);
                        first = Math.min(first, y);
                        end = Math.max(end, y + FullDataPointUtil.getHeight(p));
                    }
                }
                if (first >= end) continue;
                for (int y = first; y < end; y++) {
                    int bits = 0;
                    for (int i = 0; i < width * width; i++) {
                        var col = source.getColumnAtRelPos(x + i % width, z + i / width);
                        Kind kind = Kind.OTHER; // unknown is not air
                        for (int j = 0; j < col.size(); j++) {
                            long point = col.getLong(j);
                            int offset = y - FullDataPointUtil.getBottomY(point);
                            if (offset >= 0 && offset < FullDataPointUtil.getHeight(point)) {
                                kind = palette.apply(FullDataPointUtil.getId(point));
                                break;
                            }
                        }
                        if (kind == Kind.OTHER) { bits = 0; break; }
                        if (kind == Kind.LT) bits |= 1 << i;
                    }
                    if (bits != 0) slices.put(index(x, y, z), bits);
                }
            }
            slices.trim();
        }

        private static int index(int x, int y, int z) { return (x & 63) | ((z & 63) << 6) | (y << 12); }

        int bits(int x, int y, int z) { return slices.get(index(x, y, z)); }

        Plan plan(Kind parent, long section, int columnX, int columnZ, int minY, int bottom, int top,
                  int budget, LongFunction<Tiles> lookup) {
            if (parent != Kind.LT || DhSectionPos.getDetailLevel(section) != 6 + detail
                    || columnX < 0 || columnX >= 64 || columnZ < 0 || columnZ >= 64
                    || bottom < 0 || top > 4096 || top <= bottom || top - bottom > 128) return null;
            int width = 1 << detail, x = DhSectionPos.getMinCornerBlockX(section) + columnX * width;
            int z = DhSectionPos.getMinCornerBlockZ(section) + columnZ * width;
            if (DhSectionPos.encode((byte)6, x >> 6, z >> 6) != leaf) return null;
            var cells = new ArrayList<Cell>();
            int faces = 0;
            for (int y = bottom; y < top; y++) {
                int mask = bits(x, y, z);
                if (mask == 0) return null;
                for (; mask != 0; mask &= mask - 1) {
                    int bit = Integer.numberOfTrailingZeros(mask);
                    int dx = bit % width, dz = bit / width;
                    Tiles original = lookup.apply(BlockPos.asLong(x + dx, minY + y, z + dz));
                    if (original == null) return null;
                    Tiles tiles = simplify(original, detail);
                    faces += cost(tiles);
                    if (faces > budget) return null;
                    if (!tiles.boxes().isEmpty()) cells.add(new Cell(columnX * width + dx, y, columnZ * width + dz, tiles));
                }
            }
            return new Plan(List.copyOf(cells), faces);
        }
    }

    // Cost experiment for a flat-color tier, NOT a textured mesh. Only rectangular
    // unions of equal state + paint. Ignore light splits and keep all slopes separate.
    private record Span(DetailSnapshot.Material material, int x, int y, int z, int ex, int ey, int ez) {
        Span rotate() { return new Span(material, y, z, x, ey, ez, ex); }
        Span row() { return new Span(material, 0, y, z, 0, ey, ez); }
    }

    static int mergedCost(List<Cell> cells) {
        int slopes = 0;
        var spans = new ArrayList<Span>();
        for (Cell cell : cells) for (Box box : cell.tiles.boxes()) {
            if (box.tilt() != null) {
                slopes += box.tilt().mesh() == null ? 12 : box.tilt().mesh().end(5);
            } else {
                int x = cell.x * 256, y = cell.y * 256, z = cell.z * 256;
                spans.add(new Span(box.material(), x + box.min(0), y + box.min(1), z + box.min(2),
                        x + box.max(0), y + box.max(1), z + box.max(2)));
            }
        }
        for (int axis = 0; axis < 3; axis++) {
            spans.sort(Comparator.comparingInt(Span::x));
            var rows = new HashMap<Span, Span>();
            var next = new ArrayList<Span>();
            for (Span s : spans) {
                Span prev = rows.put(s.row(), s);
                if (prev == null) continue;
                if (prev.ex == s.x) rows.put(s.row(), new Span(s.material, prev.x, s.y, s.z, s.ex, s.ey, s.ez));
                else next.add(prev.rotate());
            }
            for (Span s : rows.values()) next.add(s.rotate());
            spans = next;
        }
        return slopes + spans.size() * 6;
    }

    static int cost(Tiles tiles) {
        int sum = 0;
        for (Box box : tiles.boxes()) {
            Tilt t = box.tilt();
            sum += t == null ? 6 : t.mesh() == null ? 12 : t.mesh().end(5);
        }
        return sum;
    }

    // Baseline only: keep low-cost shapes (including single slopes at D1). Otherwise
    // use a tight bound per occupied block, never one solid 2x2 or 4x4 footprint.
    static Tiles simplify(Tiles original, int detail) {
        int limit = detail == 1 ? 12 : 6;
        if (cost(original) <= limit) return original;
        int x = 256, y = 256, z = 256, ex = 0, ey = 0, ez = 0;
        for (Box box : original.boxes()) {
            x = Math.min(x, box.min(0)); y = Math.min(y, box.min(1)); z = Math.min(z, box.min(2));
            ex = Math.max(ex, box.max(0)); ey = Math.max(ey, box.max(1)); ez = Math.max(ez, box.max(2));
        }
        var material = original.representative();
        return new Tiles(List.of(Box.of(x, y, z, ex, ey, ez, material)), material, true);
    }
}
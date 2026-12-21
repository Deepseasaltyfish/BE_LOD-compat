package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Material;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.PreviewValue;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Rail;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BiConsumer;

/** Evict in the same units we read. Writers hold DetailStore's monitor; DH lookups never take it. */
final class SnapshotCache {
    private static final int CHUNK_BYTES = 384, POSITION_BYTES = 40;
    private final long limit;
    @FunctionalInterface
    interface Eviction {
        /** Forget the chunk's disk-read marker; return true if its contents were complete. */
        boolean onEvict(long chunk);
    }
    private final Eviction eviction;
    private final Cache<Long, Preview> previews;
    private final ConcurrentHashMap<Long, Chunk> chunks = new ConcurrentHashMap<>();
    private final LinkedHashMap<Long, Chunk> clock = new LinkedHashMap<>();
    private final HashMap<DetailSnapshot, Shared> palette = new HashMap<>();
    private long weight, evictions, oversizedCells;
    private int positions;

    // One immutable (packed position, palette entry) per cell, no boxed Long or map node.
    // Single writer. Readers keep their local table across a resize and never see a moved
    // probe chain: deletions leave tombstones until the next table is published.
    private record Cell(long pos, Shared value) {}
    private static final class Chunk {
        private static final Cell DELETED = new Cell(0, null);
        private volatile AtomicReferenceArray<Cell> cells = new AtomicReferenceArray<>(8);
        private int size, used;
        volatile boolean referenced;

        private static int slot(AtomicReferenceArray<Cell> table, long pos) {
            int mask = table.length() - 1;
            int i = (int)HashCommon.mix(pos) & mask;
            for (;;) {
                Cell cell = table.get(i);
                if (cell == null || (cell != DELETED && cell.pos == pos)) return i;
                i = (i + 1) & mask;
            }
        }

        Shared get(long pos) {
            var table = cells;
            Cell cell = table.get(slot(table, pos));
            return cell != null && cell.pos == pos ? cell.value : null;
        }

        Shared put(long pos, Shared value) {
            if (used * 3 >= cells.length() * 2) rehash(size * 3 >= cells.length() * 2 ? cells.length() * 2 : cells.length());
            Cell old = cells.getAndSet(slot(cells, pos), new Cell(pos, value));
            if (old != null) return old.value;
            used++;
            size++;
            return null;
        }

        Shared remove(long pos) {
            int i = slot(cells, pos);
            Cell old = cells.get(i);
            if (old == null) return null;
            cells.set(i, DELETED);
            size--;
            if (size > 0 && cells.length() > 8 && size * 6 < cells.length()) rehash(cells.length() / 2);
            return old.value;
        }

        private void rehash(int length) {
            var next = new AtomicReferenceArray<Cell>(length);
            for (int i = 0; i < cells.length(); i++) {
                Cell cell = cells.get(i);
                if (cell != null && cell != DELETED) next.set(slot(next, cell.pos), cell);
            }
            used = size;
            cells = next;
        }

        void forEach(java.util.function.Consumer<Cell> action) {
            var table = cells;
            for (int i = 0; i < table.length(); i++) {
                var cell = table.get(i);
                if (cell != null && cell != DELETED) action.accept(cell);
            }
        }
    }

    // Full record equality includes paint, transforms and reduction status. Only identical
    // snapshots share geometry, and the last eviction also releases the palette entry.
    private static final class Shared {
        final DetailSnapshot data;
        final int bytes;
        int references;

        Shared(DetailSnapshot data) {
            this.data = data;
            int cost = 208;
            if (data instanceof DetailSnapshot.Rail rail) cost += rail.bed().length() * 2;
            else for (var box : ((DetailSnapshot.Tiles)data).boxes()) {
                cost += (box.tilt() == null ? 96 : 152) + box.material().state().length() * 2;
                if (box.tilt() != null && box.tilt().mesh() != null) cost += box.tilt().mesh().bytes();
            }
            bytes = cost;
        }
    }

    // The 20-bit local coordinate and a 12-bit dictionary index normally fit in one int.
    // Rail snapshots are already small immutable values; keep the parent and bed height,
    // not only the bed name. Never keep any LT geometry in this tier.
    record Preview(int[] cells, int[] wideIds, PreviewValue[] palette, boolean complete, int bytes) {
        PreviewValue lookup(long pos) {
            int key = (ChunkCodec.local(pos) << 12) ^ Integer.MIN_VALUE;
            int i = Arrays.binarySearch(cells, key);
            if (i < 0) i = ~i;
            if (i >= cells.length || (cells[i] & ~4095) != key) return null;
            return value(i);
        }

        int local(int i) { return (cells[i] ^ Integer.MIN_VALUE) >>> 12; }
        PreviewValue value(int i) { return palette[wideIds == null ? cells[i] & 4095 : wideIds[i]]; }

        Material get(long pos) { return lookup(pos) instanceof Material material ? material : null; }
    }

    static final class PreviewBuilder {
        private final HashMap<PreviewValue, Integer> ids = new HashMap<>();
        private long[] entries;
        private int count;
        boolean overflow;

        PreviewBuilder(int size) { entries = new long[Math.max(8, size)]; }

        void add(long pos, PreviewValue value) {
            if (value == null) return;
            if (count == ChunkCodec.MAX_CELLS) { overflow = true; return; }
            if (count == entries.length) entries = Arrays.copyOf(entries, count * 2);
            int id = ids.computeIfAbsent(value, ignored -> ids.size());
            entries[count++] = ((long)ChunkCodec.local(pos) << 32) | id;
        }

        Preview build(boolean complete) {
            Arrays.sort(entries, 0, count);
            var cells = new int[count];
            var wide = ids.size() > 4096 ? new int[count] : null;
            for (int i = 0; i < count; i++) {
                int id = (int)entries[i];
                cells[i] = ((int)(entries[i] >>> 32) << 12) ^ Integer.MIN_VALUE;
                if (wide == null) cells[i] |= id;
                else wide[i] = id;
            }
            PreviewValue[] palette = new PreviewValue[ids.size()];
            int bytes = 256 + (wide == null ? 4 : 8) * count;
            for (var e : ids.entrySet()) {
                PreviewValue value = e.getKey();
                palette[e.getValue()] = value;
                bytes += value instanceof Material m ? 96 + 2 * m.state().length() : 128 + 2 * ((Rail)value).bed().length();
            }
            return new Preview(cells, wide, palette, complete && !overflow, bytes);
        }
    }

    SnapshotCache(long limit, Eviction eviction) {
        this.limit = limit;
        this.eviction = eviction;
        previews = CacheBuilder.newBuilder().maximumWeight((long)ModConfigs.Session.PREVIEW_MIB << 20)
                .weigher((Long key, Preview preview) -> preview.bytes()).build();
    }

    Preview preview(long pos) { return previews.getIfPresent(chunk(pos)); }

    void forgetPreview(long pos) { previews.invalidate(chunk(pos)); }

    void cachePreview(long key, Preview preview) { previews.put(key, preview); }

    private void remember(long key, Chunk victim, boolean complete) {
        if (ModConfigs.Session.PREVIEW_MIB == 0 || victim.size > ChunkCodec.MAX_CELLS) return;
        Preview old = previews.getIfPresent(key);
        if (old != null && old.complete()) return;
        var builder = new PreviewBuilder(victim.size);
        victim.forEach(cell -> builder.add(cell.pos, cell.value.data.previewValue()));
        cachePreview(key, builder.build(complete));
    }

    static long chunk(long pos) {
        return ChunkPos.asLong(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4);
    }

    DetailSnapshot get(long pos, boolean fine) {
        Chunk chunk = chunks.get(chunk(pos));
        if (chunk == null) return null;
        Shared value = chunk.get(pos);
        if (value == null) return null;
        if (fine && !chunk.referenced) chunk.referenced = true;
        return value.data;
    }

    DetailSnapshot put(long pos, DetailSnapshot data) {
        long key = chunk(pos);
        Chunk chunk = chunks.get(key);
        if (chunk == null) {
            chunk = new Chunk();
            chunks.put(key, chunk);
            clock.put(key, chunk);
            weight += CHUNK_BYTES;
        }
        Shared shared = palette.computeIfAbsent(data, Shared::new);
        if (shared.references++ == 0) weight += shared.bytes;
        weight += POSITION_BYTES;
        positions++;
        release(chunk.put(pos, shared));
        // Second chance for chunks used by actual models, not far-away color samples.
        // Do not evict the very chunk being populated in the middle of its SQL cursor.
        while (weight > limit && clock.size() > 1) {
            var first = clock.pollFirstEntry();
            Chunk victim = first.getValue();
            if (victim == chunk || victim.referenced) {
                victim.referenced = false;
                clock.put(first.getKey(), victim);
                continue;
            }
            // Publish the small fallback before removing the geometry from DH readers.
            remember(first.getKey(), victim, eviction.onEvict(first.getKey()));
            chunks.remove(first.getKey());
            victim.forEach(cell -> release(cell.value));
            weight -= CHUNK_BYTES;
            evictions++;
        }
        if (weight > limit) {
            // One pathological chunk exceeds the entire dimension budget. Preserve its
            // resident prefix instead of cycling through it on every build. Still persist the row.
            remove(pos);
            oversizedCells++;
        }
        return shared.data;
    }

    private void release(Shared old) {
        if (old == null) return;
        positions--;
        weight -= POSITION_BYTES;
        if (--old.references == 0) {
            palette.remove(old.data);
            weight -= old.bytes;
        }
    }

    void remove(long pos) {
        long key = chunk(pos);
        Chunk chunk = chunks.get(key);
        if (chunk == null) return;
        release(chunk.remove(pos));
        if (chunk.size == 0) {
            chunks.remove(key);
            clock.remove(key);
            weight -= CHUNK_BYTES;
        }
    }

    void forEach(BiConsumer<Long, DetailSnapshot> consumer) {
        chunks.values().forEach(chunk -> chunk.forEach(cell -> consumer.accept(cell.pos, cell.value.data)));
    }

    boolean nearLimit() { return weight >= limit * 3 / 4; }

    String stats() {
        return "positions=" + positions + ", unique=" + palette.size() + ", MiB=" + (weight >> 20)
                + ", evictedChunks=" + evictions + ", oversizedCells=" + oversizedCells + ", previewChunks=" + previews.size();
    }
}

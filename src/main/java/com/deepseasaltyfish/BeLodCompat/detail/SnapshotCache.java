package com.deepseasaltyfish.BeLodCompat.detail;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BiConsumer;
import java.util.function.LongConsumer;

/** Evict in the same units we read. Writers hold DetailStore's monitor; DH lookups never take it. */
final class SnapshotCache {
    private static final int CHUNK_BYTES = 384, POSITION_BYTES = 40;
    private final long limit;
    private final LongConsumer evicted;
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

    SnapshotCache(long limit, LongConsumer evicted) {
        this.limit = limit;
        this.evicted = evicted;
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
            chunks.remove(first.getKey());
            evicted.accept(first.getKey());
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

    String stats() {
        return "positions=" + positions + ", unique=" + palette.size() + ", MiB=" + (weight >> 20)
                + ", evictedChunks=" + evictions + ", oversizedCells=" + oversizedCells;
    }
}

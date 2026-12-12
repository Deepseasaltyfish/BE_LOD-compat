package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.mojang.logging.LogUtils;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongConsumer;

/** Hot cache. Keep snapshots after chunk unload: that is when DH needs them. */
public final class DetailStore {
    private static final ConcurrentHashMap<String, DetailStore> LEVELS = new ConcurrentHashMap<>();
    private volatile DetailDatabase database;
    private final SnapshotCache blocks;
    private final LongAdder misses = new LongAdder();
    private int ticks;

    DetailStore() { this((long)ModConfigs.Session.CACHE_MIB << 20); }

    DetailStore(long bytes) {
        blocks = new SnapshotCache(bytes, key -> {
            if (database != null) database.evicted(key);
        });
    }

    private final Cache<Long, Integer> observed = CacheBuilder.newBuilder().maximumSize(4096).build();
    private final ConcurrentHashMap<Long, Boolean> dirty = new ConcurrentHashMap<>();
    private final Cache<Long, Set<Long>> dependentRegions = CacheBuilder.newBuilder().maximumSize(8192).build();

    public static DetailStore forLevel(String dimension) {
        return LEVELS.computeIfAbsent(dimension, ignored -> new DetailStore());
    }

    public static void unload(String dimension) {
        LEVELS.computeIfPresent(dimension, (key, store) -> { store.close(); return null; });
    }

    public static void clear() {
        LEVELS.keySet().forEach(DetailStore::unload);
        if (ModConfigs.Session.DETAILS && ModConfigs.Session.PERSIST) DetailDatabase.finishSession();
    }

    void open(Path file) { open(file, null); }

    public synchronized void open(Path file, ChunkScanAccess scanner) {
        if (database != null) return;
        database = new DetailDatabase(this, file, scanner);
        // The first client packets may precede multiplayer login.
        blocks.forEach(database::change);
        LogUtils.getLogger().info("[BE_LOD] Detailed snapshot cache: {}", file);
    }

    synchronized CompletableFuture<Void> close() {
        DetailDatabase db = database;
        database = null;
        return db == null ? CompletableFuture.completedFuture(null) : db.close();
    }

    boolean contains(long key) { return blocks.get(key, false) != null; }

    // Lighting queries must neither promote nor queue neighboring snapshots.
    Tiles peekTiles(int x, int y, int z) {
        return blocks.get(BlockPos.asLong(x, y, z), false) instanceof Tiles tiles ? tiles : null;
    }

    synchronized boolean restore(DetailDatabase source, long key, DetailSnapshot data) {
        // A packet or a deletion may have won while the worker was decoding this row.
        if (source != database || source.pending(key) || contains(key)) return false;
        if (data instanceof Tiles tiles) data = tiles.forCurrentSettings();
        blocks.put(key, data);
        if (!contains(key)) return false;
        if (data instanceof Rail) invalidateChildren(key);
        return true;
    }

    // V1 lost external control points. Keep the old mesh visible until a saved LT tag replaces it.
    boolean needsSavedData(long key) {
        DetailSnapshot old = blocks.get(key, false);
        return old == null || needsUpgrade(old);
    }

    private static boolean needsUpgrade(DetailSnapshot data) {
        return ModConfigs.Session.TRANSFORMS && data instanceof Tiles tiles && tiles.legacyApproximation();
    }

    synchronized boolean fill(DetailDatabase source, long key, DetailSnapshot data) {
        if (source != database || source.pending(key) || !needsSavedData(key) || !source.canFill(SnapshotCache.chunk(key))) return false;
        data = blocks.put(key, data);
        source.change(key, data);
        if (data instanceof Rail) invalidateChildren(key);
        return true;
    }

    // Called under the store monitor once per completed chunk, not once per decoded BE.
    void readFinished(DetailDatabase source, long chunk, int layers, int restored) {
        if (source != database || (restored == 0 && !ModConfigs.Session.DEBUG_COLORS)) return;
        int x = ChunkPos.getX(chunk) << 4, z = ChunkPos.getZ(chunk) << 4;
        invalidate(region(x, z), layers & 0x7f, false);
    }

    boolean reading(long key) {
        DetailDatabase db = database;
        return db != null && db.reading(key);
    }

    // Only the model hook knows that this exact position should contain a holder. Never
    // scan save files for sparse coarse color samples or the neighbours of a rail bed.
    DetailSnapshot model(int x, int y, int z) {
        DetailSnapshot data = get(x, y, z);
        DetailDatabase db = database;
        if (db != null && (data == null || needsUpgrade(data))) db.missingModel(BlockPos.asLong(x, y, z));
        return data;
    }

    private DetailSnapshot lookup(long key) {
        DetailSnapshot data = blocks.get(key, true);
        DetailDatabase db = database;
        if (data == null && db != null) {
            data = db.buffered(key);
            if (data == null) db.request(key, 0);
        }
        return data;
    }

    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    void report(boolean lt, DetailSnapshot data, String dimension, int x, int y, int z) {
        if (lt && !(data instanceof Tiles) && (ModConfigs.Session.DEBUG_COLORS || ModConfigs.debugLogging)) misses.increment();
        if (!ModConfigs.debugLogging) return;
        String status = lt ? (data instanceof Tiles t ? (t.approximate() ? "LT reduced" : "LT exact") : "LT missing snapshot")
                : (data instanceof Rail ? "IR snapshot" : "IR fallback");
        if (reported.add(status)) {
            LogUtils.getLogger().info("[BE_LOD] First DH model {} in {} at {}, {}, {}: {}", status, dimension, x, y, z, data);
        }
    }

    void reportBox(boolean lt, int detail, Material material, String dimension, int x, int y, int z) {
        if (!ModConfigs.debugLogging) return;
        String status = (lt ? "LT" : "IR") + " detail=" + detail + (material == null ? " solid" : " textured");
        if (reported.add(status)) {
            LogUtils.getLogger().info("[BE_LOD] First DH box {} in {} at {}, {}, {}: {}", status, dimension, x, y, z, material);
        }
    }

    private static long region(int x, int z) { return ((long)(x >> 6) << 32) | ((z >> 6) & 0xffffffffL); }

    // Track the layers actually requested for this 64x64 area. Do not invalidate all ancestors
    // for each arriving chunk. Through 64x64 each sample grid fits a single such area.
    private void observe(int x, int z, int detail) {
        if (detail > 6) return;
        long key = region(x, z);
        int flag = 1 << detail;
        Integer mask = observed.getIfPresent(key);
        if (mask == null || (mask & flag) == 0) observed.asMap().merge(key, flag, (a, b) -> a | b);
    }

    public DetailSnapshot get(int x, int y, int z) {
        observe(x, z, 0);
        return lookup(BlockPos.asLong(x, y, z));
    }

    // DH supplies the minimum corner of a downsampled cell, not the position of the winning block.
    // Both the color event and the textured box path must pick the same state AND paint.
    Material representative(boolean lt, int x, int y, int z, int detail) {
        if (detail <= 0) return material(lt, get(x, y, z), x, z);
        observe(x, z, detail);
        int width = 1 << detail;
        int samples = Math.min(4, width);
        MaterialVotes votes = new MaterialVotes();
        DetailDatabase db = database;
        boolean requested = false;
        for (int dz = 0; dz < samples; dz++) {
            int sz = z + dz * (width - 1) / (samples - 1);
            for (int dx = 0; dx < samples; dx++) {
                int sx = x + dx * (width - 1) / (samples - 1);
                long key = BlockPos.asLong(sx, y, sz);
                // Through 16x16 all samples share one chunk. Only enqueue it once, not 16 times.
                DetailSnapshot data = blocks.get(key, false);
                if (data == null && db != null) data = db.buffered(key);
                if (data == null && !requested && db != null) {
                    db.request(key, detail);
                    requested = detail <= 4;
                }
                Material m = material(lt, data, sx, sz);
                if (m != null) votes.add(m, 1);
            }
        }
        return votes.winner();
    }

    private Material material(boolean lt, DetailSnapshot data, int x, int z) {
        if (lt) return data instanceof Tiles tiles ? tiles.representative() : null;
        return data instanceof Rail rail ? bed(rail, x, z) : null;
    }

    public boolean capture(BlockPos pos, CompoundTag root, boolean lt, boolean mainRail) {
        if (lt) return publish(pos, DetailSnapshot.readTiles(root));
        synchronized (this) {
            DetailSnapshot old = blocks.get(pos.asLong(), false);
            Rail next = Rail.read(root, pos, mainRail, old instanceof Rail rail ? rail : null);
            return publish(pos, next);
        }
    }

    synchronized boolean publish(BlockPos pos, DetailSnapshot next) {
        if (next == null) return false;
        long key = pos.asLong();
        if (next.equals(blocks.get(key, false))) return true;
        next = blocks.put(key, next);
        if (database != null) database.change(key, next);
        changed(pos);
        return true;
    }

    public synchronized void remove(BlockPos pos) {
        blocks.remove(pos.asLong());
        if (database != null) database.change(pos.asLong(), null);
        changed(pos);
    }

    private void changed(BlockPos pos) {
        invalidateRegion(region(pos.getX(), pos.getZ()));
        invalidateChildren(pos.asLong());
    }

    private void invalidateChildren(long key) {
        Set<Long> children = dependentRegions.getIfPresent(key);
        if (children != null) children.forEach(this::invalidateRegion);
    }

    private void invalidateRegion(long region) {
        Integer mask = observed.getIfPresent(region);
        if (mask != null) invalidate(region, mask, true);
    }

    private void invalidate(long region, int mask, boolean neighbours) {
        int x = (int)(region >> 32), z = (int)region;
        for (int bits = mask; bits != 0 && dirty.size() < 4096; bits &= bits - 1) {
            int detail = Integer.numberOfTrailingZeros(bits);
            long section = DhSectionPos.encode((byte)(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + detail), x >> detail, z >> detail);
            // Live edits still need DH's neighbour refresh. Disk reads only repair this mesh.
            if (neighbours) dirty.put(section, true);
            else dirty.putIfAbsent(section, false);
        }
    }

    void drain(LongConsumer reload) { drain(reload, reload); }

    void drain(LongConsumer reload, LongConsumer local) {
        int budget = dirty.size() >= 32 ? 4 : 2;
        for (var entry : dirty.entrySet()) {
            long key = entry.getKey();
            boolean neighbours = entry.getValue();
            if (!dirty.remove(key, neighbours)) continue;
            (neighbours ? reload : local).accept(key);
            if (--budget == 0) break;
        }
        if ((ModConfigs.Session.DEBUG_COLORS || ModConfigs.debugLogging) && ++ticks % 200 == 0) logStats();
    }

    private synchronized void logStats() {
        LogUtils.getLogger().info("[BE_LOD] Details: {}, LT model misses={}, dirty={}, {}", blocks.stats(),
                misses.sum(), dirty.size(), database == null ? "memory only" : database.stats());
    }

    public Material bed(Rail rail, int x, int z) {
        if (ModConfigs.overrideIrRailBlock) return new Material(ModConfigs.getValidatedOverrideId(), -1);
        String id = rail.bed();
        if (rail.parent() != null) {
            long key = rail.parent().asLong();
            long childRegion = region(x, z);
            if (childRegion != region(rail.parent().getX(), rail.parent().getZ())) {
                Set<Long> regions = dependentRegions.asMap().computeIfAbsent(key, ignored -> ConcurrentHashMap.newKeySet());
                if (regions.size() < 64) regions.add(childRegion);
            }
            if ((id.isEmpty() || ModConfigs.getIrDataFromParentDirectly)
                    && lookup(key) instanceof Rail parent && !parent.bed().isEmpty()) id = parent.bed();
        }
        if (id.isEmpty() || (ModConfigs.replaceIrIfAir && id.equals("minecraft:air"))) id = ModConfigs.getValidatedOverrideId();
        return id.equals("minecraft:air") ? null : new Material(id, -1);
    }
}

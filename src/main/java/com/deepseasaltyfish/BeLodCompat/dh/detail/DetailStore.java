package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.detail.MaterialVotes;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.logging.LogUtils;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;

import java.nio.file.Path;
import java.util.LinkedHashMap;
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
    private final LongAdder misses = new LongAdder(), pendingMisses = new LongAdder(), previewHits = new LongAdder();
    private int ticks;

    DetailStore() { this((long)ModConfigs.Session.CACHE_MIB << 20); }

    DetailStore(long bytes) {
        blocks = new SnapshotCache(bytes, key -> database != null && database.evicted(key));
    }

    private final DetailDistance distance = new DetailDistance();
    private long distanceTick;

    boolean coarseLt(int x, int z) {
        return ModConfigs.Session.detailDistance() > 0 && distance.coarse(region(x, z));
    }

    boolean sampleDistance() { return ModConfigs.Session.detailDistance() > 0 && (distanceTick++ & 3) == 0; }

    void updateDistance(double x, double z, DetailDistance.Focus focus) {
        distance.update(x, z, ModConfigs.Session.detailDistance(), focus, distanceTick, key -> invalidate(key, 1, false));
    }

    private final Cache<Long, Integer> observed = CacheBuilder.newBuilder().maximumSize(4096).build();
    // Re-running a hash table iterator every tick can starve the same sections forever.
    // Repeated notifications merge in place, never jumping ahead of older repairs.
    private final LinkedHashMap<Long, Boolean> fine = new LinkedHashMap<>(), coarse = new LinkedHashMap<>();
    private int repairTurn;
    private long lastDrain = System.nanoTime(); // guarded by fine
    private final Cache<Long, Set<Long>> dependentRegions = CacheBuilder.newBuilder().maximumSize(8192).build();

    public static DetailStore forLevel(String dimension) {
        return LEVELS.computeIfAbsent(dimension, ignored -> new DetailStore());
    }

    public static void unload(String dimension) {
        LEVELS.computeIfPresent(dimension, (key, store) -> { store.close(); return null; });
    }

    public static void clear() {
        LEVELS.keySet().forEach(DetailStore::unload);
        if (ModConfigs.Session.PERSIST) DetailDatabase.finishSession();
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
        if (data instanceof Rail) invalidateChildren(key, false);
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
        blocks.forgetPreview(key);
        data = blocks.put(key, data);
        source.change(key, data);
        if (data instanceof Rail) invalidateChildren(key, false);
        return true;
    }

    void cachePreview(long chunk, SnapshotCache.Preview preview) {
        blocks.cachePreview(chunk, preview);
        // A loaded parent may supply the bed for IR children in another DH section.
        if (dependentRegions.size() == 0) return;
        for (int i = 0; i < preview.cells().length; i++) {
            if (preview.value(i) instanceof Rail rail && !rail.bed().isEmpty()) {
                invalidateChildren(ChunkCodec.position(chunk, preview.local(i)), false);
            }
        }
    }

    // Called under the store monitor once per completed chunk, not once per decoded BE.
    void readFinished(DetailDatabase source, long chunk, int layers, int restored) {
        if (source != database) return;
        // A zero-row completion only needs to clear pending diagnostics on model meshes.
        if (restored == 0) layers &= ModConfigs.Session.debug() == ModConfigs.DebugMode.OFF ? 0 : 1;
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
        long key = BlockPos.asLong(x, y, z);
        observe(x, z, 0);
        DetailSnapshot data = lookup(key);
        DetailDatabase db = database;
        if (db != null && (data == null || needsUpgrade(data))) db.missingModel(key);
        return data;
    }

    private DetailSnapshot lookup(long key) {
        DetailSnapshot data = blocks.get(key, true);
        if (data != null) return data;
        var preview = blocks.preview(key);
        if (preview != null && preview.lookup(key) instanceof Rail rail) return rail;
        return requestSnapshot(key);
    }

    private DetailSnapshot requestSnapshot(long key) {
        DetailDatabase db = database;
        if (db == null) return null;
        DetailSnapshot buffered = db.buffered(key);
        if (buffered != null) return buffered;
        db.request(key, 0);
        // The IO thread may have just completed a different layer's request for this chunk.
        return blocks.get(key, true);
    }

    // A side-culling probe is not evidence of a rail. It must not pull a neighboring
    // chunk into the model cache, especially at LT/IR boundaries.
    Rail peekRail(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        DetailSnapshot data = blocks.get(key, false);
        if (data != null) return data instanceof Rail rail ? rail : null;
        var preview = blocks.preview(key);
        return preview != null && preview.lookup(key) instanceof Rail rail ? rail : null;
    }

    Material preview(long key) {
        var preview = blocks.preview(key);
        return preview == null ? null : preview.get(key);
    }

    void reportMiss(boolean pending, boolean preview) {
        misses.increment();
        if (pending) pendingMisses.increment();
        if (preview) previewHits.increment();
    }

    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    void report(boolean lt, DetailSnapshot data, String dimension, int x, int y, int z) {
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
        observe(x, z, detail);
        if (detail <= 0) return sample(lt, x, y, z, 0);
        int width = 1 << detail;
        int samples = Math.min(4, width);
        MaterialVotes votes = new MaterialVotes();
        for (int dz = 0; dz < samples; dz++) {
            int sz = z + dz * (width - 1) / (samples - 1);
            for (int dx = 0; dx < samples; dx++) {
                int sx = x + dx * (width - 1) / (samples - 1);
                Material m = sample(lt, sx, y, sz, detail);
                if (m != null) votes.add(m, 1);
            }
        }
        return votes.winner();
    }

    private Material sample(boolean lt, int x, int y, int z, int detail) {
        long key = BlockPos.asLong(x, y, z);
        PreviewValue value = sampleValue(key, detail);
        if (lt) return value instanceof Material m ? m : null;
        return value instanceof Rail rail ? bed(rail, x, z, detail) : null;
    }

    private PreviewValue sampleValue(long key, int detail) {
        var data = blocks.get(key, false);
        if (data != null) return data.previewValue();
        var db = database;
        if (db != null && db.pending(key)) {
            var buffered = db.buffered(key);
            if (buffered != null) return buffered.previewValue();
            if (db.pending(key)) return null; // deletion not yet committed
        }
        var preview = blocks.preview(key);
        if (preview != null) {
            PreviewValue value = preview.lookup(key);
            if (value != null || preview.complete()) return value;
        }
        if (db != null) db.requestColor(key, detail);
        return null;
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
        blocks.forgetPreview(key);
        next = blocks.put(key, next);
        if (database != null) database.change(key, next);
        changed(pos);
        if (database != null) database.paceLiveWriter();
        return true;
    }

    public synchronized void remove(BlockPos pos) {
        blocks.forgetPreview(pos.asLong());
        blocks.remove(pos.asLong());
        if (database != null) database.change(pos.asLong(), null);
        changed(pos);
        if (database != null) database.paceLiveWriter();
    }

    private void changed(BlockPos pos) {
        invalidateRegion(region(pos.getX(), pos.getZ()));
        invalidateChildren(pos.asLong(), true);
    }

    private void invalidateChildren(long key, boolean neighbours) {
        Set<Long> children = dependentRegions.getIfPresent(key);
        if (children == null) return;
        for (long region : children) {
            Integer mask = observed.getIfPresent(region);
            if (mask != null) invalidate(region, mask, neighbours);
        }
    }

    private void invalidateRegion(long region) {
        Integer mask = observed.getIfPresent(region);
        if (mask != null) invalidate(region, mask, true);
    }

    private void invalidate(long region, int mask, boolean neighbours) {
        int x = (int)(region >> 32), z = (int)region;
        for (int bits = mask; bits != 0; bits &= bits - 1) {
            int detail = Integer.numberOfTrailingZeros(bits);
            long section = DhSectionPos.encode((byte)(DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + detail), x >> detail, z >> detail);
            // Live edits still need DH's neighbour refresh. Disk reads only repair this mesh.
            var queue = detail == 0 ? fine : coarse;
            synchronized (fine) {
                if (queue.size() >= 4096 && !queue.containsKey(section)) continue;
                if (neighbours) queue.put(section, true);
                else queue.putIfAbsent(section, false);
            }
        }
    }

    void drain(LongConsumer reload) { drain(reload, reload); }

    // With a full cache, unbounded read-ahead can evict geometry before DH gets
    // its first chance to build that mesh. Never make offline readers depend on ticks.
    synchronized boolean deferGeometry() {
        if (!blocks.nearLimit()) return false;
        synchronized (fine) {
            return fine.size() >= 48 && System.nanoTime() - lastDrain < 500_000_000L;
        }
    }

    void drain(LongConsumer reload, LongConsumer local) {
        int budget;
        synchronized (fine) {
            lastDrain = System.nanoTime();
            budget = fine.size() + coarse.size() >= 32 ? 4 : 2;
        }
        while (budget-- > 0) {
            java.util.Map.Entry<Long, Boolean> entry;
            synchronized (fine) {
                boolean prioritizeFine = coarse.isEmpty() || (!fine.isEmpty() && (++repairTurn & 3) != 0);
                entry = (prioritizeFine ? fine : coarse).pollFirstEntry();
            }
            if (entry == null) break;
            (entry.getValue() ? reload : local).accept(entry.getKey());
        }
        if ((ModConfigs.Session.debug() != ModConfigs.DebugMode.OFF || ModConfigs.debugLogging) && ++ticks % 200 == 0) logStats();
    }

    int dirtyCount() {
        synchronized (fine) { return fine.size() + coarse.size(); }
    }

    // Client ticks only. Keep a short tail so reads completed just after releasing
    // the zoom key are visible. This measures our queues, not DH GPU upload time.
    private ZoomWindow zoom;

    static final class ZoomWindow {
        final DetailDatabase.ReadTotals start;
        final long pending;
        int held, tail, peakReads, peakDirty;
        double peakZoom;

        ZoomWindow(DetailDatabase.ReadTotals start, long pending) {
            this.start = start;
            this.pending = pending;
        }

        boolean sample(double magnification, int reads, int dirty) {
            peakReads = Math.max(peakReads, reads);
            peakDirty = Math.max(peakDirty, dirty);
            if (magnification > 1) {
                peakZoom = Math.max(peakZoom, magnification);
                held++;
                tail = 0;
            } else tail++;
            return tail >= 40;
        }
    }

    void observeZoom(String dimension, double magnification) {
        var db = database;
        if (db == null) return;
        if (zoom == null) {
            if (!(magnification > 1)) return;
            zoom = new ZoomWindow(db.readTotals(), pendingMisses.sum());
        }
        if (!zoom.sample(magnification, db.readQueueSize(), dirtyCount())) return;
        var end = db.readTotals();
        var start = zoom.start;
        long previews = end.previews() - start.previews();
        LogUtils.getLogger().info("[BE_LOD] Zoom: {}, max={}x, heldTicks={}, geometryReads={}, previewReads={}, "
                        + "pendingMisses={}, peakReadQueue={}, peakDirty={}, deferredBatches={}, rejectedReads={}",
                dimension, Math.round(zoom.peakZoom * 100) / 100.0, zoom.held, end.geometry() - start.geometry(),
                previews, pendingMisses.sum() - zoom.pending, zoom.peakReads, zoom.peakDirty,
                end.deferred() - start.deferred(), end.rejected() - start.rejected());
        zoom = null;
    }

    private synchronized void logStats() {
        LogUtils.getLogger().info("[BE_LOD] Details: {}, LT model misses={}, pendingMisses={}, previewHits={}, dirty={}, {}",
                blocks.stats(), misses.sum(), pendingMisses.sum(), previewHits.sum(), dirtyCount(),
                database == null ? "memory only" : database.stats());
    }

    public Material bed(Rail rail, int x, int z) { return bed(rail, x, z, 0); }

    private Material bed(Rail rail, int x, int z, int detail) {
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
                    && sampleValue(key, detail) instanceof Rail parent && !parent.bed().isEmpty()) id = parent.bed();
        }
        id = bedId(id);
        return id.equals("minecraft:air") ? null : new Material(id, -1);
    }

    private static String bedId(String id) {
        return id.isEmpty() || (ModConfigs.replaceIrIfAir && id.equals("minecraft:air")) ? ModConfigs.getValidatedOverrideId() : id;
    }

    // An unknown neighbor is not an occluder. Even an already cached gag rail
    // must not enqueue its parent just to decide whether to hide a side face.
    boolean occludesBed(Rail rail) {
        if (ModConfigs.overrideIrRailBlock) return true;
        String id = rail.bed();
        BlockPos parent = rail.parent();
        if (parent != null && (id.isEmpty() || ModConfigs.getIrDataFromParentDirectly)) {
            Rail main = peekRail(parent.getX(), parent.getY(), parent.getZ());
            if (main == null) return false;
            if (!main.bed().isEmpty()) id = main.bed();
        }
        return !bedId(id).equals("minecraft:air");
    }
}

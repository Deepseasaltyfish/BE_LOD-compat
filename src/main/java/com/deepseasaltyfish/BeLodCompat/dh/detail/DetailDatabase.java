package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;
import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;

import static com.deepseasaltyfish.BeLodCompat.dh.detail.SnapshotCache.chunk;

/** One serialized I/O lane for all dimensions, including close/reopen of the same world. */
final class DetailDatabase {
    private static final Logger LOG = LogUtils.getLogger();
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("BE_LOD snapshot I/O").factory());
    private final DetailStore store;
    private final Path file;
    private final ScheduledFuture<?> pump;
    // Low bits identify the requesting layers. A D0 color sample (including DH's
    // adjacent render sources) is NOT a request to populate the geometry cache.
    private static final int GEOMETRY = 1 << 8;
    private final ConcurrentHashMap<Long, Integer> reads = new ConcurrentHashMap<>();
    private final LinkedHashSet<Long> modelQueue = new LinkedHashSet<>(), colorQueue = new LinkedHashSet<>(); // reads lock
    private final Cache<Long, Boolean> complete = CacheBuilder.newBuilder().maximumSize(65536).build();
    private volatile long previewReads, emptyReads, deferredBatches;
    private int batches;
    private Long previewLoading; // guarded by store; edits cancel publication, not the read request
    private volatile long geometryReads, restoredCells, scannedChunks, filledCells;
    private final LongAdder skippedWrites = new LongAdder(), rejectedReads = new LongAdder();
    private final ChunkScanAccess scanner;
    private final Map<Long, Long> probes = new ConcurrentHashMap<>(); // chunk -> one confirmed model miss
    private final Set<Long> running = new HashSet<>(); // IO lane only
    private final Cache<Long, Boolean> scanned = CacheBuilder.newBuilder().maximumSize(16384).build();
    // One active SQL cursor. Live chunk captures can evict its first rows before the last arrives.
    private Long loading; // guarded by store
    // Null payload means deletion. Identity, not snapshot equality, guards concurrent edits during commit.
    private static final class Change {
        final DetailSnapshot data;
        Change(DetailSnapshot data) { this.data = data; }
    }
    private final Map<Long, Change> pending = new ConcurrentHashMap<>();
    private volatile boolean stopped;
    private boolean warned;
    private static final int WRITE_PRIORITY = 32768;
    private static final int WRITE_PRESSURE = WRITE_PRIORITY * 2;
    // The store monitor protects this index. Once detached, an entire batch belongs to IO.
    private final Map<Long, Map<Long, Change>> outgoing = new LinkedHashMap<>();
    private Connection db;
    private SnapshotTable table;
    private boolean queued, checkedExisting, maintenanceDone;
    private long idleSince;
    private volatile int migratedChunks;
    private static final int MAX_SCANS = 8;

    DetailDatabase(DetailStore store, Path file, ChunkScanAccess scanner) {
        this.scanner = scanner;
        this.store = store;
        this.file = file;
        pump = IO.scheduleWithFixedDelay(this::runBatch, 50, 50, TimeUnit.MILLISECONDS);
    }

    void request(long pos, int detail) { enqueue(pos, GEOMETRY | (1 << Math.min(detail, 7))); }

    void requestColor(long pos, int detail) {
        int layers = 1 << Math.min(detail, 7);
        enqueue(pos, ModConfigs.Session.PREVIEW_MIB == 0 ? layers | GEOMETRY : layers);
    }

    private void enqueue(long pos, int flags) {
        if (stopped || pending(pos)) return;
        long key = chunk(pos);
        if (complete.getIfPresent(key) != null) return;
        Integer mask = reads.get(key);
        if (mask != null && (mask & flags) == flags) return;
        // Existing hits and already queued samples stay lock-free. Only admissions and
        // promotions need ordering. Never hold this lock while doing IO or taking store.
        synchronized (reads) {
            if (stopped || complete.getIfPresent(key) != null) return;
            mask = reads.get(key);
            boolean exact = (flags & GEOMETRY) != 0;
            if (mask == null && reads.size() >= (exact ? 24576 : 16384)) {
                rejectedReads.increment();
                return;
            }
            int next = mask == null ? flags : mask | flags;
            reads.put(key, next);
            if ((next & GEOMETRY) != 0) {
                colorQueue.remove(key);
                modelQueue.add(key);
            } else colorQueue.add(key);
        }
    }

    private int finishRead(long key) {
        synchronized (reads) {
            modelQueue.remove(key);
            colorQueue.remove(key);
            return reads.remove(key);
        }
    }

    boolean evicted(long chunk) {
        if (loading != null && loading == chunk) loading = null;
        return complete.asMap().remove(chunk) != null;
    }

    boolean reading(long pos) {
        long key = chunk(pos);
        return reads.containsKey(key) || probes.containsKey(key);
    }

    void missingModel(long pos) {
        if (scanner == null || stopped || pending(pos) || probes.size() >= 4096) return;
        long key = chunk(pos);
        if (scanned.getIfPresent(key) == null) probes.putIfAbsent(key, pos);
    }

    boolean canFill(long key) {
        return !stopped && complete.getIfPresent(key) != null && scanned.getIfPresent(key) == null;
    }

    // The SQL pass gets first refusal. Only ask vanilla about an exact holder still absent
    // afterwards. scanChunk reads existing block_entities, without loading/generating a LevelChunk.
    private void scanMissing() {
        if (scanner == null || pending.size() >= 16384) return;
        for (long first : probes.keySet()) {
            if (stopped || running.size() >= MAX_SCANS) return;
            if (running.contains(first) || reads.containsKey(first)) continue;
            for (int i = 0; i < 16; i++) {
                if (stopped || running.size() >= MAX_SCANS) return;
                long key = sibling(first, i);
                Long pos = probes.get(key);
                if (pos == null || running.contains(key) || reads.containsKey(key)) continue;
                if (!store.needsSavedData(pos) || pending(pos) || scanned.getIfPresent(key) != null) {
                    probes.remove(key, pos);
                } else if (!canFill(key)) {
                    request(pos, 0);
                } else {
                    startScan(key);
                }
            }
        }
    }

    // MC packs signed chunk X in the low word and Z in the high word. Replace just
    // their two low bits to visit the sixteen chunks of the same 64x64 DH section.
    private static long sibling(long chunk, int index) {
        return (chunk & ~0x300000003L) | ((long)(index >> 2) << 32) | (index & 3);
    }

    private void startScan(long key) {
        var fields = new CollectFields(new FieldSelector(ListTag.TYPE, "block_entities"));
        running.add(key);
        try {
            scanner.scanChunk(new ChunkPos(key), fields).orTimeout(15, TimeUnit.SECONDS)
                    .whenCompleteAsync((ignored, error) -> finishScan(key, fields, error), IO);
        } catch (RuntimeException failure) {
            finishScan(key, fields, failure);
        }
    }

    private void finishScan(long key, CollectFields fields, Throwable error) {
        int filled = 0;
        try {
            if (!canFill(key)) return;
            if (error != null) {
                LOG.warn("[BE_LOD] Cannot scan saved chunk {}", new ChunkPos(key), error);
                return;
            }
            scannedChunks++;
            if (!(fields.getResult() instanceof CompoundTag root)) return;
            ListTag tags = root.getList("block_entities", Tag.TAG_COMPOUND);
            for (int i = 0; i < tags.size() && !stopped; i++) {
                // Bound bursts even if all eight completions arrive together.
                if ((i & 1023) == 0 && pending.size() >= 16384) writeBatch();
                CompoundTag tag = tags.getCompound(i);
                if (!tag.contains("x", Tag.TAG_INT) || !tag.contains("y", Tag.TAG_INT) || !tag.contains("z", Tag.TAG_INT)) continue;
                var pos = new BlockPos(tag.getInt("x"), tag.getInt("y"), tag.getInt("z"));
                long packed = pos.asLong();
                if (chunk(packed) != key || BlockPos.getY(packed) != pos.getY() || !store.needsSavedData(packed) || pending(packed)) continue;
                var data = BlockDataUtil.readSavedDetail(tag, pos);
                if (data != null && store.fill(this, packed, data)) filled++;
            }
        } catch (SQLException failure) {
            disable(failure);
        } catch (RuntimeException failure) {
            LOG.warn("[BE_LOD] Cannot decode saved chunk {}", new ChunkPos(key), failure);
        } finally {
            running.remove(key);
            filledCells += filled;
            synchronized (store) {
                if (canFill(key)) scanned.put(key, true);
                probes.remove(key);
                if (!stopped) store.readFinished(this, key, 1, filled);
            }
            resume();
        }
    }

    DetailSnapshot buffered(long pos) {
        Change change = pending.get(pos);
        return change == null ? null : change.data;
    }

    int readQueueSize() { return reads.size(); }

    record ReadTotals(long geometry, long previews, long deferred, long rejected) {}

    ReadTotals readTotals() {
        return new ReadTotals(geometryReads, previewReads, deferredBatches, rejectedReads.sum());
    }

    String stats() {
        return "readQueue=" + reads.size() + ", rejectedReads=" + rejectedReads
                + ", loadedChunks=" + (geometryReads + previewReads) + ", previewReads=" + previewReads + ", emptyReads=" + emptyReads
                + ", deferredBatches=" + deferredBatches + ", restoredCells=" + restoredCells
                + ", writeQueue=" + pending.size() + ", skippedWrites=" + skippedWrites
                + ", scanQueue=" + probes.size() + ", scannedChunks=" + scannedChunks + ", filledCells=" + filledCells
                + ", migratedChunks=" + migratedChunks;
    }

    boolean pending(long pos) { return pending.containsKey(pos); }

    // Caller serializes changes to the in-memory cache and this write buffer together.
    void change(long pos, DetailSnapshot data) {
        if (stopped) return;
        if (previewLoading != null && previewLoading == chunk(pos)) previewLoading = null;
        // A saved copy can predate a live deletion even after the SQL tombstone commits.
        if (scanner != null && data == null) scanned.put(chunk(pos), true);
        Change change = new Change(data);
        pending.put(pos, change);
        outgoing.computeIfAbsent(chunk(pos), ignored -> new HashMap<>()).put(pos, change);
    }

    // Only live producers may yield, and only after publishing the complete edit. Never
    // wait on the I/O lane (saved chunk fills) or during the initial cache traversal.
    // Release the store monitor so the writer can detach a batch. A slow disk must
    // neither drop edits/tombstones nor make a single callback wait indefinitely.
    void paceLiveWriter() {
        if (stopped || pending.size() < WRITE_PRESSURE) return;
        try {
            store.wait(25);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void connect() throws Exception {
        if (db != null) return;
        Files.createDirectories(file.getParent());
        Class.forName("dh_sqlite.JDBC");
        Connection conn = DriverManager.getConnection("jdbc:dh_sqlite:" + file);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout=2000");
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=NORMAL");
            table = new SnapshotTable(conn);
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
        db = conn;
    }

    // The 50 ms timer wakes idle stores. Under load yield to scan completions and other
    // dimensions between batches, not to another timer. Never recurse on an inline future.
    private void resume() {
        if (queued || stopped) return;
        queued = true;
        IO.execute(() -> {
            queued = false;
            runBatch();
        });
    }

    private void runBatch() {
        if (stopped) return;
        try {
            if (pending.isEmpty() && reads.isEmpty() && probes.isEmpty()) {
                if (table == null && !checkedExisting) {
                    checkedExisting = true;
                    if (Files.isRegularFile(file)) connect();
                }
                if (table != null && !maintenanceDone) maintain();
                return;
            }
            idleSince = 0;
            connect();
            if (!pending.isEmpty()) writeBatch();
            // At the former drop threshold, drain writes first. Yield between batches
            // so other dimensions, scan completions and session closes still run.
            if (pending.size() >= WRITE_PRIORITY) {
                resume();
                return;
            }
            boolean deferred = !reads.isEmpty() && readBatch();
            if (!probes.isEmpty()) scanMissing();
            // A deferred batch wakes on the 50 ms pump. Do not spin the shared IO lane.
            if (!pending.isEmpty() || (!deferred && !reads.isEmpty())) resume();
        } catch (Exception | LinkageError e) {
            disable(e);
        }
    }

    private void disable(Throwable error) {
        LOG.warn("[BE_LOD] Snapshot I/O disabled for {}; continuing in memory", file, error);
        stopped = true;
        pump.cancel(false);
        closeConnection();
        synchronized (reads) {
            reads.clear();
            colorQueue.clear();
            modelQueue.clear();
        }
        probes.clear();
        synchronized (store) {
            outgoing.clear();
            pending.clear();
        }
    }

    // Only migrate in gaps between foreground requests. VACUUM needs all cached SQLite
    // statements released and runs at most once per session, after a longer idle period.
    private void maintain() throws SQLException {
        if (idleSince == 0) idleSince = System.nanoTime();
        long idle = System.nanoTime() - idleSince;
        if (idle < TimeUnit.MILLISECONDS.toNanos(500)) return;
        if (table.migrating()) {
            try {
                table.migrateBatch();
                migratedChunks = table.migrated();
            } catch (IOException | SQLException e) {
                maintenanceDone = true;
                LOG.warn("[BE_LOD] Pausing snapshot migration for {}", file, e);
            }
        } else if (idle >= TimeUnit.SECONDS.toNanos(5)) {
            maintenanceDone = true;
            table.close();
            try {
                if (SnapshotTable.compact(db, file)) LOG.info("[BE_LOD] Compacted snapshot cache {} to {} bytes", file, Files.size(file));
            } catch (SQLException | IOException e) {
                LOG.warn("[BE_LOD] Could not reclaim free pages in {}", file, e);
            } finally {
                table = new SnapshotTable(db);
            }
        }
    }

    private void writeBatch() throws SQLException {
        var batch = new LinkedHashMap<Long, Map<Long, Change>>();
        synchronized (store) {
            var iterator = outgoing.entrySet().iterator();
            int count = 0;
            while (iterator.hasNext() && count < 4096 && batch.size() < 64) {
                var entry = iterator.next();
                batch.put(entry.getKey(), entry.getValue());
                count += entry.getValue().size();
                iterator.remove();
            }
        }
        db.setAutoCommit(false);
        try {
            for (var entry : batch.entrySet()) {
                try {
                    table.write(entry.getKey(), encode(entry.getValue()));
                } catch (IOException invalid) {
                    // A corrupt blob cannot be safely merged. Keep it untouched, but don't
                    // stop persistence for all the other chunks in this dimension.
                    malformed(invalid);
                    skippedWrites.add(entry.getValue().size());
                }
            }
            db.commit();
            for (var cells : batch.values()) cells.forEach((pos, change) -> {
                // Never acknowledge a newer edit which arrived during compression/commit.
                if (pending.remove(pos, change) && change.data != null && !store.contains(pos)) complete.invalidate(chunk(pos));
            });
        } catch (SQLException | RuntimeException e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
            synchronized (store) { store.notifyAll(); }
        }
    }

    private static Map<Long, byte[]> encode(Map<Long, Change> changes) throws IOException {
        var edits = new HashMap<Long, byte[]>();
        var encoded = new IdentityHashMap<DetailSnapshot, byte[]>();
        for (var cell : changes.entrySet()) {
            DetailSnapshot data = cell.getValue().data;
            byte[] bytes = encoded.get(data);
            if (data != null && bytes == null) {
                bytes = SnapshotCodec.encode(data);
                encoded.put(data, bytes);
            }
            edits.put(cell.getKey(), bytes);
        }
        return edits;
    }

    // True only when the remaining work is waiting for DH to consume earlier repairs.
    private boolean readBatch() throws SQLException {
        int budget = 32;
        long deadline = System.nanoTime() + 12_000_000L;
        while (!stopped) {
            long first;
            boolean exact;
            boolean defer = store.deferGeometry();
            synchronized (reads) {
                if (reads.isEmpty()) return false;
                if (defer && colorQueue.isEmpty()) {
                    deferredBatches++;
                    return true;
                }
                // FIFO within each class. Give color work a turn even during a long teleport.
                exact = !defer && (colorQueue.isEmpty() || (!modelQueue.isEmpty() && (++batches & 3) != 0));
                first = (exact ? modelQueue : colorQueue).getFirst();
            }
            // Read the oldest request first, then its siblings in the same DH mesh.
            for (int i = -1; i < 16; i++) {
                if (stopped) return false;
                long key = i < 0 ? first : sibling(first, i);
                if (i >= 0 && key == first) continue;
                Integer mask = reads.get(key);
                if (mask == null || ((mask & GEOMETRY) != 0) != exact) continue;
                if (exact) readChunk(key);
                else if (!readPreview(key)) return false;
                if (--budget == 0 || System.nanoTime() >= deadline) return false;
            }
        }
        return false;
    }

    // Color-only work never inserts boxes into the model cache. A model request can
    // promote the same chunk during decoding; keep it queued until geometry is ready.
    private boolean readPreview(long key) throws SQLException {
        synchronized (store) {
            if (outgoing.containsKey(key)) return false; // commit first, never publish an old palette
            previewLoading = key;
        }
        var builder = new SnapshotCache.PreviewBuilder(64);
        boolean[] seen = {false};
        var decoded = new IdentityHashMap<byte[], DetailSnapshot.PreviewValue>();
        try {
            table.read(key, (pos, bytes) -> {
                seen[0] = true;
                if (stopped || builder.overflow) return;
                try {
                    var value = decoded.get(bytes);
                    if (value == null) {
                        value = SnapshotCodec.decodePreview(bytes);
                        if (decoded.size() < 8192) decoded.put(bytes, value);
                    }
                    builder.add(pos, value);
                } catch (IOException invalid) { malformed(invalid); }
            });
        } catch (IOException invalid) { malformed(invalid); }
        var preview = builder.build(true);
        synchronized (store) {
            if (previewLoading == null || stopped) return false;
            previewLoading = null;
            // Publish before completing the request. IR parent notifications may walk
            // the entire preview, so keep them out of the DH workers' admission lock.
            if (seen[0] && !builder.overflow && (reads.get(key) & GEOMETRY) == 0) {
                store.cachePreview(key, preview);
            }
            int mask;
            synchronized (reads) {
                if ((reads.get(key) & GEOMETRY) != 0) return true;
                if (builder.overflow) {
                    colorQueue.remove(key);
                    modelQueue.add(key);
                    reads.put(key, reads.get(key) | GEOMETRY);
                    return true;
                }
                // Empty SQL results are common at far sample points. They must not evict
                // real material palettes, nor trigger mesh repairs for nonexistent data.
                if (!seen[0]) complete.put(key, true);
                mask = finishRead(key);
            }
            previewReads++;
            if (!seen[0]) emptyReads++;
            else if (preview.cells().length != 0) store.readFinished(this, key, mask, preview.cells().length);
            return true;
        }
    }

    private void readChunk(long key) throws SQLException {
        synchronized (store) { loading = key; }
        var decoded = new IdentityHashMap<byte[], DetailSnapshot>();
        int[] restored = {0};
        try {
            table.read(key, (pos, bytes) -> {
                if (stopped || store.contains(pos) || pending(pos)) return;
                try {
                    DetailSnapshot data = decoded.get(bytes);
                    if (data == null) {
                        data = SnapshotCodec.decode(bytes);
                        // Legacy rows have distinct arrays and can be arbitrarily numerous.
                        if (decoded.size() < 8192) decoded.put(bytes, data);
                    }
                    if (store.restore(this, pos, data)) restored[0]++;
                } catch (IOException invalid) {
                    malformed(invalid);
                }
            });
        } catch (IOException invalid) {
            malformed(invalid);
        }
        if (stopped) return;
        geometryReads++;
        restoredCells += restored[0];
        synchronized (store) {
            if (loading != null) complete.put(key, true);
            loading = null;
            int layers = finishRead(key);
            // A known SQL miss awaiting vanilla data is still magenta. Do not rebuild
            // the same debug mesh a second time just to display that intermediate state.
            Long probe = probes.get(key);
            if (probe != null && !running.contains(key)) {
                if (!store.needsSavedData(probe) || pending(probe)) probes.remove(key, probe);
                else if (restored[0] == 0 && canFill(key)) layers &= ~1;
            }
            store.readFinished(this, key, layers, restored[0]);
        }
    }

    private void malformed(IOException invalid) {
        if (!warned) LOG.warn("[BE_LOD] Skipping malformed snapshot in {}", file, invalid);
        warned = true;
    }

    private void closeConnection() {
        if (db == null) return;
        try { table.close(); } catch (SQLException e) { LOG.warn("Closing statements for {}", file, e); }
        try { db.close(); } catch (SQLException e) { LOG.warn("Closing {}", file, e); }
        db = null;
    }

    // Only used at logout/server stop, never on a DH worker. The shared queue also covers
    // stores that LevelEvent.Unload already detached before the final session event.
    static void finishSession() {
        try {
            IO.submit(() -> {}).get(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOG.warn("[BE_LOD] Snapshot writes still draining in background", e);
        }
    }

    CompletableFuture<Void> close() {
        stopped = true;
        pump.cancel(false);
        return CompletableFuture.runAsync(() -> {
            try {
                if (!pending.isEmpty()) connect();
                while (!pending.isEmpty()) writeBatch();
            } catch (Exception | LinkageError e) {
                LOG.warn("[BE_LOD] Could not finish snapshot writes to {}", file, e);
                throw new CompletionException(e);
            } finally {
                closeConnection();
            }
        }, IO);
    }
}

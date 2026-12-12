package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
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

import static com.deepseasaltyfish.BeLodCompat.detail.SnapshotCache.chunk;

/** One serialized I/O lane for all dimensions, including close/reopen of the same world. */
final class DetailDatabase {
    private static final Logger LOG = LogUtils.getLogger();
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("BE_LOD snapshot I/O").factory());
    private final DetailStore store;
    private final Path file;
    private final ScheduledFuture<?> pump;
    // Request mask = DH layers that actually missed this chunk. Keep space for model
    // requests even during a flood of coarse color samples.
    private final ConcurrentHashMap<Long, Integer> reads = new ConcurrentHashMap<>();
    private final Cache<Long, Boolean> complete = CacheBuilder.newBuilder().maximumSize(16384).build();
    private volatile long loadedChunks, restoredCells, scannedChunks, filledCells;
    private final LongAdder skippedWrites = new LongAdder();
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
    private boolean overloaded, warned;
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

    void request(long pos, int detail) {
        if (stopped || pending(pos)) return;
        long key = chunk(pos);
        if (complete.getIfPresent(key) != null) return;
        int bit = 1 << Math.min(detail, 7);
        Integer mask = reads.get(key);
        if (mask != null && (mask & bit) != 0) return;
        if (mask == null && reads.size() >= (detail == 0 ? 4096 : 2048)) return;
        reads.merge(key, bit, (a, b) -> a | b);
    }

    void evicted(long chunk) {
        complete.invalidate(chunk);
        if (loading != null && loading == chunk) loading = null;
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

    String stats() {
        return "readQueue=" + reads.size() + ", loadedChunks=" + loadedChunks + ", restoredCells=" + restoredCells
                + ", writeQueue=" + pending.size() + ", skippedWrites=" + skippedWrites
                + ", scanQueue=" + probes.size() + ", scannedChunks=" + scannedChunks + ", filledCells=" + filledCells
                + ", migratedChunks=" + migratedChunks;
    }

    boolean pending(long pos) { return pending.containsKey(pos); }

    // Caller serializes changes to the in-memory cache and this write buffer together.
    void change(long pos, DetailSnapshot data) {
        if (stopped) return;
        // A saved copy can predate a live deletion even after the SQL tombstone commits.
        if (scanner != null && data == null) scanned.put(chunk(pos), true);
        if (pending.size() >= 32768 && !pending.containsKey(pos)) {
            if (!overloaded) LOG.warn("[BE_LOD] Snapshot backlog full; excess edits kept in memory only: {}", file);
            overloaded = true;
            skippedWrites.increment();
            return;
        }
        Change change = new Change(data);
        pending.put(pos, change);
        outgoing.computeIfAbsent(chunk(pos), ignored -> new HashMap<>()).put(pos, change);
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
            if (!reads.isEmpty()) readBatch();
            if (!probes.isEmpty()) scanMissing();
            if (!pending.isEmpty() || !reads.isEmpty()) resume();
        } catch (Exception | LinkageError e) {
            disable(e);
        }
    }

    private void disable(Throwable error) {
        LOG.warn("[BE_LOD] Snapshot I/O disabled for {}; continuing in memory", file, error);
        stopped = true;
        pump.cancel(false);
        closeConnection();
        reads.clear();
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

    private void readBatch() throws SQLException {
        int budget = 32;
        long deadline = System.nanoTime() + 12_000_000L;
        for (int pass = 0; pass < 2; pass++) {
            for (var request : reads.entrySet()) {
                if (pass == 0 && (request.getValue() & 1) == 0) continue;
                // Cluster the 4x4 MC chunks feeding a DH mesh so its refreshes coalesce.
                for (int i = 0; i < 16; i++) {
                    if (stopped) return;
                    long key = sibling(request.getKey(), i);
                    Integer mask = reads.get(key);
                    if (mask == null || (pass == 0 && (mask & 1) == 0)) continue;
                    readChunk(key);
                    if (--budget == 0 || System.nanoTime() >= deadline) return;
                }
            }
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
        loadedChunks++;
        restoredCells += restored[0];
        synchronized (store) {
            if (loading != null) complete.put(key, true);
            loading = null;
            int layers = reads.remove(key);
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

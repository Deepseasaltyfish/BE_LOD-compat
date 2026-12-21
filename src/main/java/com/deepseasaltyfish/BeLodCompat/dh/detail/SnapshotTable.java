package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.function.BiConsumer;

/** IO lane only. A chunk lives either in the original row table or in a single packed
 * record. Switching formats and applying edits are part of the same transaction. */
final class SnapshotTable implements AutoCloseable {
    private final Connection db;
    private final PreparedStatement packed, rows, save, clearRows, clearPacked, upsert, delete;
    private long cursor = Long.MIN_VALUE;
    private boolean migrating = true;
    private int migrated;

    SnapshotTable(Connection db) throws SQLException {
        this.db = db;
        try (Statement st = db.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS snapshots(chunk INTEGER NOT NULL, pos INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(chunk,pos)) WITHOUT ROWID");
            st.execute("CREATE TABLE IF NOT EXISTS snapshot_chunks(chunk INTEGER PRIMARY KEY, data BLOB NOT NULL)");
        }
        packed = db.prepareStatement("SELECT length(data),data FROM snapshot_chunks WHERE chunk=?");
        rows = db.prepareStatement("SELECT pos,length(data),data FROM snapshots WHERE chunk=?");
        save = db.prepareStatement("INSERT OR REPLACE INTO snapshot_chunks VALUES(?,?)");
        clearRows = db.prepareStatement("DELETE FROM snapshots WHERE chunk=?");
        clearPacked = db.prepareStatement("DELETE FROM snapshot_chunks WHERE chunk=?");
        upsert = db.prepareStatement("INSERT OR REPLACE INTO snapshots VALUES(?,?,?)");
        delete = db.prepareStatement("DELETE FROM snapshots WHERE chunk=? AND pos=?");
    }

    private Map<Long, byte[]> packed(long key) throws SQLException, IOException {
        packed.setLong(1, key);
        try (ResultSet r = packed.executeQuery()) {
            if (!r.next()) return null;
            if (r.getLong(1) > ChunkCodec.MAX_COMPRESSED) throw new IOException("Oversize chunk blob");
            return ChunkCodec.decode(key, r.getBytes(2));
        }
    }

    // Oversized legacy chunks remain streamable even if they cannot be packed.
    private boolean legacy(long key, BiConsumer<Long, byte[]> consumer, boolean packing) throws SQLException, IOException {
        int count = 0, size = 0;
        rows.setLong(1, key);
        try (ResultSet r = rows.executeQuery()) {
            while (r.next()) {
                long pos = r.getLong(1);
                if (SnapshotCache.chunk(pos) != key || r.getLong(2) > SnapshotCodec.MAX_BYTES || r.getLong(2) <= 0)
                    throw new IOException("Invalid legacy position or size");
                if (packing && (++count > ChunkCodec.MAX_CELLS || (size += r.getInt(2)) > ChunkCodec.MAX_PAYLOAD)) return false;
                consumer.accept(pos, r.getBytes(3));
            }
        }
        return true;
    }

    void read(long key, BiConsumer<Long, byte[]> consumer) throws SQLException, IOException {
        var cells = packed(key);
        if (cells == null) legacy(key, consumer, false);
        else cells.forEach(consumer);
    }

    private void editRows(long key, Map<Long, byte[]> edits) throws SQLException {
        for (var entry : edits.entrySet()) {
            byte[] data = entry.getValue();
            var stmt = data == null ? delete : upsert;
            stmt.setLong(1, key);
            stmt.setLong(2, entry.getKey());
            if (data != null) stmt.setBytes(3, data);
            stmt.executeUpdate();
        }
    }

    // Called inside a transaction. Never rebuild a chunk from the (possibly evicted or
    // lower-detail) hot cache. An unchanged live capture need not rewrite a packed blob.
    void write(long key, Map<Long, byte[]> edits) throws SQLException, IOException {
        var old = packed(key);
        Map<Long, byte[]> cells = old == null ? new HashMap<>() : old;
        if (old == null && !legacy(key, cells::put, true)) {
            editRows(key, edits);
            return;
        }
        boolean fromRows = old == null && !cells.isEmpty();
        boolean changed = fromRows;
        for (var entry : edits.entrySet()) {
            byte[] data = entry.getValue();
            byte[] previous = data == null ? cells.remove(entry.getKey()) : cells.put(entry.getKey(), data);
            if (!Arrays.equals(previous, data)) changed = true;
        }
        if (!changed) return;
        if (cells.size() > ChunkCodec.MAX_CELLS || cells.values().stream().mapToLong(a -> a.length).sum() > ChunkCodec.MAX_PAYLOAD) {
            if (old != null) {
                clearPacked.setLong(1, key);
                clearPacked.executeUpdate();
                editRows(key, cells);
            } else editRows(key, edits);
            return;
        }
        if (cells.isEmpty()) {
            clearPacked.setLong(1, key);
            clearPacked.executeUpdate();
        } else {
            save.setLong(1, key);
            save.setBytes(2, ChunkCodec.encode(key, cells));
            save.executeUpdate();
        }
        if (fromRows) {
            clearRows.setLong(1, key);
            clearRows.executeUpdate();
            migrated++;
        }
    }

    boolean migrating() { return migrating; }
    int migrated() { return migrated; }

    // A restart needs no progress file: committed chunks are no longer in snapshots.
    void migrateBatch() throws SQLException, IOException {
        long[] keys = new long[32];
        int n = 0;
        try (var select = db.prepareStatement("SELECT DISTINCT chunk FROM snapshots WHERE chunk>=? ORDER BY chunk LIMIT 32")) {
            select.setLong(1, cursor);
            try (var r = select.executeQuery()) {
                while (r.next()) keys[n++] = r.getLong(1);
            }
        }
        if (n == 0) { migrating = false; return; }
        long deadline = System.nanoTime() + 12_000_000L;
        db.setAutoCommit(false);
        try {
            for (int i = 0; i < n; i++) {
                write(keys[i], Map.of());
                if (keys[i] == Long.MAX_VALUE) { migrating = false; break; }
                cursor = keys[i] + 1;
                if (System.nanoTime() >= deadline) break;
            }
            db.commit();
        } catch (SQLException | IOException | RuntimeException e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
        }
    }

    @Override public void close() throws SQLException {
        for (var stmt : List.of(packed, rows, save, clearRows, clearPacked, upsert, delete)) stmt.close();
    }

    private static long pragma(Connection db, String name) throws SQLException {
        try (var st = db.createStatement(); var r = st.executeQuery("PRAGMA " + name)) {
            return r.getLong(1);
        }
    }

    static boolean compact(Connection db, Path file) throws SQLException, IOException {
        long free = pragma(db, "freelist_count"), pages = pragma(db, "page_count"), size = pragma(db, "page_size");
        if (free * 4 < pages || free * size < (4 << 20)) return false;
        if (Files.getFileStore(file).getUsableSpace() < 2 * pages * size + (64L << 20)) return false;
        try (var st = db.createStatement()) {
            st.execute("VACUUM");
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        return true;
    }
}
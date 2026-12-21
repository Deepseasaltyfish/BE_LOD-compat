package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** Independent zlib streams. A dictionary entry is the original V1/V2 payload, not a
 * re-encoding under the current geometry budget. Equal entries share one byte[] on read. */
final class ChunkCodec {
    private static final int VERSION = 1;
    static final int MAX_CELLS = 131072;
    static final int MAX_PAYLOAD = 16 << 20;
    static final int MAX_COMPRESSED = MAX_PAYLOAD + (2 << 20);

    static int local(long pos) {
        return ((BlockPos.getY(pos) & 4095) << 8) | ((BlockPos.getZ(pos) & 15) << 4) | (BlockPos.getX(pos) & 15);
    }

    static long position(long chunk, int index) {
        return BlockPos.asLong((ChunkPos.getX(chunk) << 4) | (index & 15), index >>> 8,
                (ChunkPos.getZ(chunk) << 4) | ((index >>> 4) & 15));
    }

    static byte[] encode(long chunk, Map<Long, byte[]> cells) throws IOException {
        if (cells.size() > MAX_CELLS) throw new IOException("Too many snapshot positions");
        int[] order = new int[cells.size()];
        int i = 0;
        for (long pos : cells.keySet()) order[i++] = local(pos);
        Arrays.sort(order);
        var bytes = new ByteArrayOutputStream();
        var zip = new Deflater(Deflater.BEST_SPEED);
        try (var out = new DataOutputStream(new DeflaterOutputStream(bytes, zip, 8192))) {
            out.writeByte(VERSION);
            out.writeInt(order.length);
            var dictionary = new HashMap<ByteBuffer, Integer>();
            int previous = -1, total = 0;
            for (int index : order) {
                byte[] data = cells.get(position(chunk, index));
                if (data == null || data.length == 0 || data.length > SnapshotCodec.MAX_BYTES || index <= previous)
                    throw new IOException("Invalid snapshot position or payload");
                writeInt(out, index - previous);
                previous = index;
                Integer id = dictionary.putIfAbsent(ByteBuffer.wrap(data), dictionary.size() + 1);
                if (id == null) {
                    if ((total += data.length) > MAX_PAYLOAD) throw new IOException("Oversize snapshot dictionary");
                    writeInt(out, 0);
                    writeInt(out, data.length);
                    out.write(data);
                } else writeInt(out, id);
            }
        } finally {
            zip.end();
        }
        return bytes.toByteArray();
    }

    static Map<Long, byte[]> decode(long chunk, byte[] bytes) throws IOException {
        if (bytes.length > MAX_COMPRESSED) throw new IOException("Oversize compressed chunk");
        var cells = new HashMap<Long, byte[]>();
        try (var in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes))))) {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Unknown chunk format");
            int count = in.readInt();
            if (count < 0 || count > MAX_CELLS) throw new IOException("Invalid snapshot count");
            var dictionary = new ArrayList<byte[]>();
            int index = -1, total = 0;
            for (int i = 0; i < count; i++) {
                int delta = readInt(in), id = readInt(in);
                index += delta;
                if (delta == 0 || index >= (1 << 20) || id > dictionary.size()) throw new IOException("Invalid snapshot reference");
                if (id == 0) {
                    int size = readInt(in);
                    if (size == 0 || size > SnapshotCodec.MAX_BYTES || (total += size) > MAX_PAYLOAD)
                        throw new IOException("Invalid snapshot size");
                    byte[] data = new byte[size];
                    in.readFully(data);
                    dictionary.add(data);
                    id = dictionary.size();
                }
                cells.put(position(chunk, index), dictionary.get(id - 1));
            }
            if (in.read() != -1) throw new IOException("Trailing chunk data"); // also verifies zlib checksum
        }
        return cells;
    }

    private static void writeInt(DataOutputStream out, int value) throws IOException {
        while (value >= 128) {
            out.writeByte(value | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static int readInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift <= 14; shift += 7) {
            int b = in.readUnsignedByte();
            value |= (b & 127) << shift;
            if (b < 128) return value;
        }
        throw new IOException("Invalid chunk integer");
    }
}
package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import net.minecraft.core.BlockPos;

import java.io.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** Versioned snapshot payload. No Minecraft registry IDs, atlas IDs or live objects on disk. */
final class SnapshotCodec {
    static final int MAX_BYTES = 512 * 1024;
    private static final int VERSION = 2;

    static byte[] encode(DetailSnapshot snapshot) throws IOException {
        var bytes = new ByteArrayOutputStream(128);
        var out = new DataOutputStream(bytes);
        out.writeByte(VERSION);
        if (snapshot instanceof Rail rail) {
            out.writeByte(1);
            out.writeShort(rail.bottom());
            out.writeShort(rail.top());
            out.writeUTF(rail.bed());
            out.writeBoolean(rail.parent() != null);
            if (rail.parent() != null) out.writeLong(rail.parent().asLong());
        } else {
            Tiles tiles = (Tiles)snapshot;
            out.writeByte(2);
            out.writeBoolean(tiles.approximate());
            var palette = new LinkedHashMap<Material, Integer>();
            if (tiles.representative() != null) palette.put(tiles.representative(), 0);
            for (Box box : tiles.boxes()) palette.computeIfAbsent(box.material(), m -> palette.size());
            out.writeByte(palette.size());
            for (Material m : palette.keySet()) {
                out.writeUTF(m.state());
                out.writeInt(m.argb());
            }
            out.writeByte(tiles.boxes().size());
            for (Box box : tiles.boxes()) {
                Tilt tilt = box.tilt();
                int kind = tilt == null ? 0 : tilt.mesh() == null ? 1 : 2;
                out.writeLong(box.bounds() | (long)palette.get(box.material()) << 48 | (long)kind << 56);
                if (kind == 2) tilt.mesh().write(out);
                else if (kind == 1) {
                    out.writeLong(tilt.a()); out.writeLong(tilt.b());
                    out.writeLong(tilt.c()); out.writeLong(tilt.d());
                    out.writeByte(tilt.flips());
                }
            }
        }
        return bytes.toByteArray();
    }

    static DetailSnapshot decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Oversize detail snapshot");
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        int version = in.readUnsignedByte();
        if (version != 1 && version != VERSION) throw new IOException("Unknown detail snapshot version");
        DetailSnapshot result = switch (in.readUnsignedByte()) {
            case 1 -> {
                int lo = in.readUnsignedShort(), hi = in.readUnsignedShort();
                String bed = in.readUTF();
                if (lo >= hi || hi > 256 || bed.length() > 256) throw new IOException("Invalid bed");
                yield new Rail(lo, hi, bed, in.readBoolean() ? BlockPos.of(in.readLong()) : null);
            }
            case 2 -> readTiles(in, version);
            default -> throw new IOException("Unknown snapshot type");
        };
        if (in.available() != 0) throw new IOException("Trailing snapshot bytes");
        return result;
    }

    private static Tiles readTiles(DataInputStream in, int version) throws IOException {
        boolean approximate = in.readBoolean();
        Material[] palette = new Material[in.readUnsignedByte()];
        if (palette.length > 129) throw new IOException("Invalid palette size");
        for (int i = 0; i < palette.length; i++) {
            String state = in.readUTF();
            if (state.isBlank() || state.length() > 1024) throw new IOException("Invalid material");
            palette[i] = new Material(state, in.readInt());
        }
        int count = in.readUnsignedByte();
        if (count > 128 || (count == 0) != (palette.length == 0)) throw new IOException("Invalid box count");
        var boxes = new ArrayList<Box>(count);
        for (int i = 0; i < count; i++) {
            long packed = in.readLong();
            int id = (int)(packed >>> 48) & 255;
            int kind = (int)(packed >>> 56);
            if (id >= palette.length || kind > version) throw new IOException("Invalid box header");
            Tilt tilt = kind != 1 ? null : new Tilt(in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readUnsignedByte());
            Box box = new Box(packed & 0xffffffffffffL, palette[id], tilt);
            for (int axis = 0; axis < 3; axis++) {
                if (box.min(axis) >= box.max(axis)) throw new IOException("Invalid box bounds");
                if (tilt != null) for (int c = 0; c < 8; c++) {
                    if (tilt.coordinate(c, axis) > 256) throw new IOException("Invalid corner");
                }
            }
            if (kind == 2) box = new Box(box.bounds(), box.material(), Tilt.clipped(ClippedMesh.read(in, box)));
            boxes.add(box);
        }
        return new Tiles(boxes, count == 0 ? null : palette[0], approximate, version == 1 && approximate);
    }
}

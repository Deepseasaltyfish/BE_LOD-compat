package com.deepseasaltyfish.BeLodCompat.detail;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Arrays;

/** Immutable, outward-wound triangles in DH units. Three 9-bit coordinates per vertex. */
public final class ClippedMesh {
    static final int MAX_TRIANGLES = 48;
    private final int[] vertices;
    // Cumulative triangle counts by LT texture direction (DOWN, UP, NORTH, SOUTH, WEST, EAST).
    private final long ends;

    ClippedMesh(int[] vertices, int size, long ends) {
        this.vertices = Arrays.copyOf(vertices, size);
        this.ends = ends;
    }

    public int start(int face) { return face == 0 ? 0 : end(face - 1); }
    public int end(int face) { return (int)(ends >>> (8 * face)) & 255; }
    public int vertex(int part, int corner) { return vertices[3 * part + Math.min(2, corner)]; }
    public int bytes() { return 40 + vertices.length * 4; }
    @Override public int hashCode() { return 31 * Long.hashCode(ends) + Arrays.hashCode(vertices); }
    @Override public boolean equals(Object other) {
        return this == other || other instanceof ClippedMesh mesh && ends == mesh.ends && Arrays.equals(vertices, mesh.vertices);
    }

    void write(DataOutput out) throws IOException {
        for (int i = 0; i < 6; i++) out.writeByte(end(i));
        for (int vertex : vertices) out.writeInt(vertex);
    }

    static ClippedMesh read(DataInput in, DetailSnapshot.Box bounds) throws IOException {
        int count = 0;
        long ends = 0;
        for (int i = 0; i < 6; i++) {
            int next = in.readUnsignedByte();
            if (next < count || next > MAX_TRIANGLES) throw new IOException("Invalid clipped face count");
            ends |= (long)next << (8 * i);
            count = next;
        }
        if (count == 0) throw new IOException("Empty clipped mesh");
        int[] points = new int[count * 3];
        for (int i = 0; i < points.length; i++) {
            int p = points[i] = in.readInt();
            if (p >>> 27 != 0) throw new IOException("Invalid clipped point");
            for (int a = 0; a < 3; a++) {
                int v = (p >>> (a * 9)) & 511;
                if (v < bounds.min(a) || v > bounds.max(a)) throw new IOException("Point outside clipped box");
            }
        }
        return new ClippedMesh(points, points.length, ends);
    }
}
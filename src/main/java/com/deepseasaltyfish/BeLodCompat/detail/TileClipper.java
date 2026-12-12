package com.deepseasaltyfish.BeLodCompat.detail;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.logging.LogUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Optional LT adapter. Only called while capturing numeric box arrays, never by DH mesh workers. */
final class TileClipper {
    // Same geometry is often painted many ways. Never key by faceCache, material or mutable NBT.
    private record Key(int grid, int[] box) {
        @Override public int hashCode() { return 31 * grid + Arrays.hashCode(box); }
        @Override public boolean equals(Object other) {
            return other instanceof Key key && grid == key.grid && Arrays.equals(box, key.box);
        }
    }
    private static final Cache<Key, Tilt> CACHE = CacheBuilder.newBuilder().maximumSize(4096).build();
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final Access LT = bind();

    private static Access bind() {
        try { return new Access(); }
        catch (ClassNotFoundException absent) { return null; }
        catch (ReflectiveOperationException | LinkageError e) {
            LogUtils.getLogger().warn("[BE_LOD] LT clipping unavailable, using bounds", e);
            return null;
        }
    }

    static Tilt clip(int[] values, int start, int grid) {
        if (LT == null) return null;
        Key key = new Key(grid, Arrays.copyOfRange(values, start, values.length));
        Tilt existing = CACHE.getIfPresent(key);
        if (existing != null) return existing;
        try {
            ClippedMesh mesh = LT.capture(key);
            if (mesh == null) return null;
            Tilt result = Tilt.clipped(mesh);
            CACHE.put(key, result);
            return result;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (WARNED.compareAndSet(false, true)) LogUtils.getLogger().warn("[BE_LOD] LT clip failed, using bounds", e);
            return null;
        }
    }

    private static final class Access {
        private static final String MATH = "team.creative.creativecore.common.util.math.";
        private final Class<?> type = Class.forName("team.creative.littletiles.common.math.box.LittleTransformableBox");
        private final Constructor<?> ctor = type.getConstructor(int.class, int[].class);
        private final Method request = type.getMethod("requestCache");
        private final Class<?> facing = Class.forName(MATH + "base.Facing");
        private final Object[] directions = facing.getEnumConstants();
        private final Method face = request.getReturnType().getMethod("get", facing);
        private final Field axis = face.getReturnType().getField("axisStrips");
        private final Method slopes = face.getReturnType().getMethod("tiltedSorted");
        private final Class<?> fan = Class.forName(MATH + "geo.VectorFan");
        private final Method count = fan.getMethod("count"), get = fan.getMethod("get", int.class);
        private final Class<?> vec = get.getReturnType();
        private final Field[] xyz = {vec.getField("x"), vec.getField("y"), vec.getField("z")};

        Access() throws ReflectiveOperationException {
            String[] expected = {"DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST"};
            for (int i = 0; i < expected.length; i++) if (!expected[i].equals(((Enum<?>)directions[i]).name()))
                throw new ReflectiveOperationException("Unexpected LT face order");
        }

        ClippedMesh capture(Key key) throws ReflectiveOperationException {
            // New numeric box, not the live tile. LT clips slopes AND fills the axis-aligned cut surfaces.
            Object cache = request.invoke(ctor.newInstance(0, key.box));
            int[] points = new int[ClippedMesh.MAX_TRIANGLES * 3];
            int size = 0;
            long ends = 0;
            for (int i = 0; i < 6; i++) {
                Object group = face.invoke(cache, directions[i]);
                for (int pass = 0; pass < 2; pass++) {
                    var fans = (Iterable<?>)(pass == 0 ? axis.get(group) : slopes.invoke(group));
                    if (fans == null) continue;
                    for (Object strip : fans) {
                        int n = (int)count.invoke(strip);
                        if (n < 3) continue;
                        int a = point(strip, 0, key), b = point(strip, 1, key);
                        for (int j = 2; j < n; j++) {
                            int c = point(strip, j, key);
                            if (a < 0 || b < 0 || c < 0) return null;
                            if (hasArea(a, b, c)) {
                                if (size == points.length) return null;
                                points[size++] = a; points[size++] = b; points[size++] = c;
                            }
                            b = c;
                        }
                    }
                }
                ends |= (long)(size / 3) << (8 * i);
            }
            return size == 0 ? null : new ClippedMesh(points, size, ends);
        }

        private int point(Object strip, int i, Key key) throws ReflectiveOperationException {
            Object v = get.invoke(strip, i);
            int result = 0;
            for (int a = 0; a < 3; a++) {
                float value = xyz[a].getFloat(v);
                int min = key.box[a], max = key.box[a + 3];
                if (!Float.isFinite(value) || value < min - 0.01f || value > max + 0.01f) return -1;
                int q = Math.round(Math.clamp(value, min, max) * 256f / key.grid);
                result |= q << (9 * a);
            }
            return result;
        }

        private static boolean hasArea(int a, int b, int c) {
            int x = a & 511, y = (a >>> 9) & 511, z = a >>> 18;
            int ax = (b & 511) - x, ay = ((b >>> 9) & 511) - y, az = (b >>> 18) - z;
            int bx = (c & 511) - x, by = ((c >>> 9) & 511) - y, bz = (c >>> 18) - z;
            return ay * bz != az * by || az * bx != ax * bz || ax * by != ay * bx;
        }
    }
}
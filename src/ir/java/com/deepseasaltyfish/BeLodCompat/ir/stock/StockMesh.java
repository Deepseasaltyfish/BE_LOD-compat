package com.deepseasaltyfish.BeLodCompat.ir.stock;

import cam72cam.immersiverailroading.model.StockModel;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.common.ModelRenderer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;

/** UMC 1.4 moved Model and ModelGroup out of model.common.mesh. Even a direct field
 * read using 'var' would bake the compile-time package into StockModel.model's descriptor. */
record StockMesh(Object mesh) {
    private static final Field MODEL, FACE_START, FACE_END;
    private static final Method GROUPS, MIN, MAX;
    private static final MethodHandle RENDERER;

    static {
        try {
            MODEL = StockModel.class.getField("model");
            Class<?> mesh = MODEL.getType();
            Class<?> group = Class.forName(mesh.getPackageName() + ".ModelGroup", false, mesh.getClassLoader());
            FACE_START = group.getField("faceStart");
            FACE_END = group.getField("faceEnd");
            GROUPS = mesh.getMethod("getGroups");
            MIN = mesh.getMethod("minOfGroups", Iterable.class);
            MAX = mesh.getMethod("maxOfGroups", Iterable.class);
            // Link StockModel -> mesh -> renderer once. UMC can release and replace the renderer.
            var lookup = MethodHandles.lookup();
            var factory = lookup.findStatic(ModelRenderer.class, "getRendererFor",
                    MethodType.methodType(ModelRenderer.class, mesh));
            RENDERER = MethodHandles.filterReturnValue(lookup.unreflectGetter(MODEL), factory);
        } catch (ReflectiveOperationException e) {
            throw new LinkageError("Incompatible IR/UMC stock mesh API: " + e, e);
        }
    }

    static ModelRenderer renderer(StockModel<?, ?> stock) {
        try {
            return (ModelRenderer) RENDERER.invokeExact(stock);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Cannot obtain UMC stock renderer", e);
        }
    }

    static StockMesh of(StockModel<?, ?> stock) {
        try {
            return new StockMesh(MODEL.get(stock));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    double radius() {
        try {
            var names = ((Map<?, ?>) GROUPS.invoke(mesh)).keySet();
            var min = (Vec3d) MIN.invoke(mesh, names);
            var max = (Vec3d) MAX.invoke(mesh, names);
            double dx = Math.max(Math.abs(min.x), Math.abs(max.x));
            double dy = Math.max(Math.abs(min.y), Math.abs(max.y));
            double dz = Math.max(Math.abs(min.z), Math.abs(max.z));
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read UMC stock bounds", e);
        }
    }

    int[] ranges(Collection<String> names) {
        try {
            var groups = (Map<?, ?>) GROUPS.invoke(mesh);
            int[] ranges = new int[names.size() * 2];
            int used = 0;
            for (String name : names.stream().sorted().toList()) {
                var group = groups.get(name);
                if (group == null) continue;
                int start = FACE_START.getInt(group);
                int end = FACE_END.getInt(group);
                if (end < start) continue;
                int first = start * 3;
                int count = (end - start + 1) * 3;
                if (used != 0 && ranges[used - 2] + ranges[used - 1] == first) {
                    ranges[used - 1] += count;
                } else {
                    ranges[used++] = first;
                    ranges[used++] = count;
                }
            }
            return Arrays.copyOf(ranges, used);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read UMC stock face ranges", e);
        }
    }
}

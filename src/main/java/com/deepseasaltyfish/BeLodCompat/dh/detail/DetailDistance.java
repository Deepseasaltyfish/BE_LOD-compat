package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.util.function.LongConsumer;

/** DH retains finished meshes. Track only 64x64 model regions actually containing LT, not all terrain.
 * One immutable camera sample per update; no worker ever touches a live camera or DH's zoom singleton. */
final class DetailDistance {
    @FunctionalInterface interface Focus { boolean covers(double x, double z); }
    private record View(double x, double z, int limit, Focus focus, long tick) {}
    private static final class Tier {
        volatile boolean coarse;
        long keepUntil;

        Tier(long key, View view) { update(key, view, true); }

        boolean update(long key, View view, boolean initial) {
            double cx = (key >> 32) * 64.0 + 32, cz = (int)key * 64.0 + 32;
            double dx = cx - view.x, dz = cz - view.z;
            if (view.focus != null && view.focus.covers(cx, cz)) keepUntil = view.tick + 20;
            double limit = view.limit + (initial || coarse ? 0 : 32);
            boolean next = view.limit > 0 && view.tick >= keepUntil && dx * dx + dz * dz > limit * limit;
            if (next == coarse) return false;
            coarse = next;
            return true;
        }
    }

    private final Cache<Long, Tier> tiers = CacheBuilder.newBuilder().maximumSize(4096).build();
    private volatile View view = new View(0, 0, 0, null, 0);

    boolean coarse(long key) {
        var tier = tiers.getIfPresent(key);
        if (tier == null) tier = tiers.asMap().computeIfAbsent(key, k -> new Tier(k, view));
        return tier.coarse;
    }

    // Only the client thread mutates a published tier. Existing dirty queues merge repeated changes.
    void update(double x, double z, int limit, Focus focus, long tick, LongConsumer dirty) {
        var next = new View(x, z, limit, focus, tick);
        view = next;
        for (var entry : tiers.asMap().entrySet()) {
            if (entry.getValue().update(entry.getKey(), next, false)) dirty.accept(entry.getKey());
        }
    }
}

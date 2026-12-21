package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Material;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;

/** Count full (state, ARGB) pairs. Uniform cells need no histogram; ties keep encounter order. */
public final class MaterialVotes {
    private Material first;
    private long weight;
    private Object2LongLinkedOpenHashMap<Material> counts;

    public void add(Material material, int amount) {
        if (counts == null) {
            if (first == null) first = material;
            if (first.equals(material)) {
                weight += amount;
                return;
            }
            counts = new Object2LongLinkedOpenHashMap<>(4);
            counts.put(first, weight);
        }
        counts.addTo(material, amount);
    }

    public Material winner() {
        if (counts == null) return first;
        Material best = first;
        long max = 0;
        var entries = counts.object2LongEntrySet().fastIterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (entry.getLongValue() > max) {
                best = entry.getKey();
                max = entry.getLongValue();
            }
        }
        return best;
    }
}

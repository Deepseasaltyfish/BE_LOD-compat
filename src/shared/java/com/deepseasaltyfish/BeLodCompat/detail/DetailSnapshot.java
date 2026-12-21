package com.deepseasaltyfish.BeLodCompat.detail;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.List;

/** Immutable values only: no level, BE, mutable NBT, baked model or atlas ID crosses threads. */
public sealed interface DetailSnapshot {
    // Enough to color a DH cell without holding on to any LT geometry.
    sealed interface PreviewValue permits Material, Rail {}
    record Material(String state, int argb) implements PreviewValue {}

    default PreviewValue previewValue() {
        return this instanceof Tiles tiles ? tiles.representative() : (Rail)this;
    }

    // DH vertices are in 1/256 units. Maxima are exclusive, packed minus one so 256 fits.
    record Box(long bounds, Material material, Tilt tilt) {
        public static Box of(int x, int y, int z, int ex, int ey, int ez, Material material) {
            return of(x, y, z, ex, ey, ez, material, null);
        }
        public static Box of(int x, int y, int z, int ex, int ey, int ez, Material material, Tilt tilt) {
            return new Box(x | (long)y << 8 | (long)z << 16 | (long)(ex - 1) << 24
                    | (long)(ey - 1) << 32 | (long)(ez - 1) << 40, material, tilt);
        }
        public int min(int axis) { return (int)(bounds >>> (8 * axis)) & 255; }
        public int max(int axis) { return 1 + ((int)(bounds >>> (24 + 8 * axis)) & 255); }
        public int volume() { return (max(0) - min(0)) * (max(1) - min(1)) * (max(2) - min(2)); }
    }

    record Tiles(List<Box> boxes, Material representative, boolean approximate, boolean legacyApproximation) implements DetailSnapshot {
        public Tiles(List<Box> boxes, Material representative, boolean approximate) {
            this(boxes, representative, approximate, false);
        }
        public Tiles { boxes = List.copyOf(boxes); }

        public Tiles forCurrentSettings() {
            if (boxes.size() <= TileSettings.MAX_BOXES && TileSettings.TRANSFORMS) return this;
            TileBuilder builder = new TileBuilder(256);
            builder.approximate = approximate;
            for (Box box : boxes) {
                Tilt tilt = TileSettings.TRANSFORMS ? box.tilt : null;
                if (box.tilt != tilt) builder.approximate = true;
                builder.add(box.material, box.min(0), box.min(1), box.min(2), box.max(0), box.max(1), box.max(2), tilt);
            }
            Tiles result = builder.build();
            return new Tiles(result.boxes, representative, result.approximate, legacyApproximation);
        }
    }

    // The parent supplies only the material. Gag rails have their own independent heights.
    record Rail(int bottom, int top, String bed, BlockPos parent) implements DetailSnapshot, PreviewValue {
        // An empty UMC stack is a present, empty compound. Missing means the parent may arrive later.
        private static String bedId(CompoundTag owner, String key) {
            if (!owner.contains(key, Tag.TAG_COMPOUND)) return "";
            CompoundTag item = owner.getCompound(key);
            if (item.isEmpty()) return "minecraft:air";
            String id = item.getString("id");
            return id.length() <= 256 ? id : "";
        }

        public static Rail read(CompoundTag root, BlockPos pos, boolean main, Rail previous) {
            CompoundTag data = root.getCompound("instanceData");
            String bed = bedId(root.getCompound("umcUpdate"), "renderBed");
            if (bed.isEmpty() && main) {
                bed = bedId(data.getCompound("info").getCompound("settings"), "bedItem");
            }
            if (!data.contains("height", Tag.TAG_ANY_NUMERIC)) {
                if (previous == null || bed.isEmpty()) return previous;
                return new Rail(previous.bottom, previous.top, bed, previous.parent);
            }
            float h = data.getFloat("height");
            CompoundTag replaced = data.getCompound("replaced");
            if (replaced.contains("height", Tag.TAG_ANY_NUMERIC)) h = Math.min(h, replaced.getFloat("height"));
            if (!Float.isFinite(h)) return previous;
            BlockPos parent = null;
            if (!main && data.contains("parent", Tag.TAG_COMPOUND)) {
                CompoundTag offset = data.getCompound("parent");
                parent = pos.offset(offset.getInt("X"), offset.getInt("Y"), offset.getInt("Z")).immutable();
            }
            return ofHeight(h, bed, parent);
        }

        public static Rail ofHeight(float h, String bed, BlockPos parent) {
            int units = Math.min(256, Math.round(Math.abs(h) * 256));
            return h < 0 ? new Rail(Math.min(255, units), 256, bed, parent)
                    : new Rail(0, Math.max(1, units), bed, parent);
        }
    }

    static Tiles readTiles(CompoundTag root) {
        if (!root.contains("content", Tag.TAG_COMPOUND)) return null; // partial update, not an empty block
        int grid = root.contains("grid") ? root.getInt("grid") : 16;
        if (grid <= 0 || grid > 65536) return null;
        TileBuilder result = new TileBuilder(grid);
        CompoundTag content = root.getCompound("content");
        result.readParent(content);
        ListTag children = content.getList("children", Tag.TAG_COMPOUND);
        for (int i = 0; i < children.size() && !result.full(); i++) result.readParent(children.getCompound(i));
        return result.build();
    }

    final class TileBuilder {
        // Separate bounded work space from the configurable output budget.
        private final MaterialVotes votes = new MaterialVotes();
        private final int grid, limit, window;
        private final List<Box> boxes = new ArrayList<>(2);
        private int remaining = 4096;
        private boolean approximate;
        private TileReduction reduction;
        private boolean compacted;
        private int x = 256, y = 256, z = 256, ex, ey, ez;

        public TileBuilder(int grid) { this(grid, TileSettings.MAX_BOXES); }
        public TileBuilder(int grid, int limit) {
            this.grid = grid;
            this.limit = limit;
            this.window = Math.max(48, limit + 16);
        }
        boolean full() { return remaining <= 0; }
        boolean consume() { return --remaining > 0; }

        private void readParent(CompoundTag parent) {
            remaining--;
            CompoundTag tiles = parent.getCompound("tiles");
            for (String state : tiles.getAllKeys()) {
                if (!consume()) return;
                if (state.isBlank() || state.length() > 1024) continue;
                ListTag list = tiles.getList(state, Tag.TAG_INT_ARRAY);
                Material material = new Material(state, -1);
                for (int i = 0; i < list.size(); i++) {
                    if (!consume()) return;
                    int[] a = list.getIntArray(i);
                    if (a.length == 1) material = new Material(state, a[0]);
                    else if (a.length >= 7) {
                        // [faceCache, minXYZ, maxXYZ, optional transform ...]
                        addArray(material, a, 1);
                    }
                }
            }
        }

        private int scale(int n) { return (n * 256 + grid / 2) / grid; }

        // NBT includes a leading face cache, live LittleBox.getArray() does not.
        public void addArray(Material m, int[] values, int start) {
            if (values.length < start + 6) return;
            Tilt tilt = null;
            if (values.length > start + 6) {
                if (TileSettings.TRANSFORMS && reduction == null) tilt = Tilt.decode(values, start, grid);
                approximate |= tilt == null;
            }
            add(m, values[start], values[start+1], values[start+2], values[start+3], values[start+4], values[start+5], tilt);
        }

        public void add(Material m, int a, int b, int c, int d, int e, int f) {
            add(m, a, b, c, d, e, f, null);
        }

        private void add(Material m, int a, int b, int c, int d, int e, int f, Tilt tilt) {
            if ((m.argb >>> 24) == 0 || a < 0 || b < 0 || c < 0 || d > grid || e > grid || f > grid
                    || d <= a || e <= b || f <= c) return;
            a = Math.min(255, scale(a)); b = Math.min(255, scale(b)); c = Math.min(255, scale(c));
            d = Math.max(a + 1, scale(d)); e = Math.max(b + 1, scale(e)); f = Math.max(c + 1, scale(f));
            x = Math.min(x, a); y = Math.min(y, b); z = Math.min(z, c);
            ex = Math.max(ex, d); ey = Math.max(ey, e); ez = Math.max(ez, f);
            votes.add(m, (d - a) * (e - b) * (f - c));
            if (boxes.size() == window && reduction == null) {
                // One bounded attempt before switching to streaming rasterization.
                if (!compacted) TileReduction.compact(boxes);
                compacted = true;
                if (boxes.size() == window) reduction = new TileReduction(boxes);
            }
            if (reduction == null) boxes.add(Box.of(a, b, c, d, e, f, m, tilt));
            else reduction.add(m, a, b, c, d, e, f);
        }

        public Tiles build() {
            Material representative = votes.winner();
            if (representative == null) return full() ? null : new Tiles(List.of(), null, approximate);
            if (full()) return new Tiles(List.of(Box.of(0, 0, 0, 256, 256, 256, representative)), representative, true);
            if (reduction == null) {
                if (boxes.size() > limit) TileReduction.compact(boxes);
                if (boxes.size() <= limit) return new Tiles(boxes, representative, approximate);
                reduction = new TileReduction(boxes);
            }
            Box bounds = Box.of(x, y, z, ex, ey, ez, representative);
            return new Tiles(reduction.reduce(bounds, limit), representative, true);
        }
    }
}

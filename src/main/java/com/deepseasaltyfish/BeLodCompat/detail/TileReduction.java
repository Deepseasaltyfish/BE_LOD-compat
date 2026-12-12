package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Box;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Material;

import java.util.ArrayList;
import java.util.List;

/** Only allocated for over-budget snapshots, never on a DH mesh thread. */
final class TileReduction {

    // Merge only rectangular unions. Differently painted tiles and gaps must survive intact.
    static void compact(List<Box> boxes) {
        next: for (int i = boxes.size() - 1; i > 0; i--) {
            Box a = boxes.get(i);
            if (a.tilt() != null) continue;
            for (int j = 0; j < i; j++) {
                Box b = boxes.get(j);
                if (b.tilt() != null || !a.material().equals(b.material())) continue;
                long difference = a.bounds() ^ b.bounds();
                for (int axis = 0; axis < 3; axis++) {
                    // One min byte and its corresponding max byte may differ.
                    if ((difference & ~(0xff0000ffL << (axis * 8))) != 0) continue;
                    if (a.max(axis) < b.min(axis) || b.max(axis) < a.min(axis)) continue;
                    boxes.set(j, Box.of(Math.min(a.min(0), b.min(0)), Math.min(a.min(1), b.min(1)),
                            Math.min(a.min(2), b.min(2)), Math.max(a.max(0), b.max(0)),
                            Math.max(a.max(1), b.max(1)), Math.max(a.max(2), b.max(2)), a.material()));
                    boxes.remove(i);
                    continue next;
                }
            }
        }
    }

    // Flat arrays, not 512 Cell objects. A nonempty sliver still competes by its actual overlap.
    private final Material[] cells = new Material[512];
    private final int[] coverage = new int[512];
    private int remaining = 8192;

    TileReduction(List<Box> boxes) {
        for (Box box : boxes) add(box.material(), box.min(0), box.min(1), box.min(2), box.max(0), box.max(1), box.max(2));
    }

    void add(Material m, int x, int y, int z, int ex, int ey, int ez) {
        if (remaining < 0) return;
        for (int k = z >> 5; k * 32 < ez; k++) {
            int depth = Math.min(ez, k * 32 + 32) - Math.max(z, k * 32);
            for (int j = y >> 5; j * 32 < ey; j++) {
                int area = depth * (Math.min(ey, j * 32 + 32) - Math.max(y, j * 32));
                for (int i = x >> 5; i * 32 < ex; i++) {
                    if (--remaining < 0) return;
                    int volume = area * (Math.min(ex, i * 32 + 32) - Math.max(x, i * 32));
                    int index = i + j * 8 + k * 64;
                    if (volume > coverage[index]) {
                        coverage[index] = volume;
                        cells[index] = m;
                    }
                }
            }
        }
    }

    List<Box> reduce(Box bounds, int limit) {
        if (remaining < 0) return List.of(bounds);
        List<Box> result = pack(cells.clone(), 8, bounds, limit);
        if (result != null) return result;
        Material[] coarse = new Material[64];
        int[] best = new int[64];
        for (int i = 0; i < cells.length; i++) {
            int index = ((i >> 1) & 3) | ((i >> 2) & 12) | ((i >> 3) & 48);
            if (coverage[i] > best[index]) {
                best[index] = coverage[i];
                coarse[index] = cells[i];
            }
        }
        result = pack(coarse, 4, bounds, limit);
        return result == null ? List.of(bounds) : result;
    }

    // Grow X runs into Y rectangles, then Z boxes. Clip to the original bounds (e.g. thin panels).
    private static List<Box> pack(Material[] grid, int n, Box bounds, int limit) {
        int size = 256 / n;
        List<Box> boxes = new ArrayList<>();
        for (int p = 0; p < grid.length; p++) {
            Material m = grid[p];
            if (m == null) continue;
            if (boxes.size() == limit) return null;
            int x = p % n, y = p / n % n, z = p / (n * n);
            int ex = x + 1, ey = y + 1, ez = z + 1;
            while (ex < n && m.equals(grid[p + ex - x])) ex++;
            rows: while (ey < n) {
                for (int i = x; i < ex; i++) if (!m.equals(grid[i + n * (ey + n * z)])) break rows;
                ey++;
            }
            layers: while (ez < n) {
                for (int j = y; j < ey; j++) for (int i = x; i < ex; i++) {
                    if (!m.equals(grid[i + n * (j + n * ez)])) break layers;
                }
                ez++;
            }
            for (int k = z; k < ez; k++) for (int j = y; j < ey; j++) {
                int row = n * (j + n * k);
                java.util.Arrays.fill(grid, row + x, row + ex, null);
            }
            boxes.add(Box.of(Math.max(x * size, bounds.min(0)), Math.max(y * size, bounds.min(1)),
                    Math.max(z * size, bounds.min(2)), Math.min(ex * size, bounds.max(0)),
                    Math.min(ey * size, bounds.max(1)), Math.min(ez * size, bounds.max(2)), m));
        }
        return boxes;
    }
}

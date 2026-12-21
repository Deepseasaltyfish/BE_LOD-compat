package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Tiles;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs.VoxyDebug;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.logging.LogUtils;
import me.cortex.voxy.api.SectionModelProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.io.IOException;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Live LT access ends at capture(). Neo Voxy owns section storage and mesh scheduling. */
public final class LittleTilesProvider implements SectionModelProvider {
    private volatile VoxyDebug debug = VoxyDebug.OFF;
    private volatile int distance = 384;

    @Override public boolean zoomBoost() { return ModConfigs.zoomBoost; }
    @Override public int detailDistance() { return distance; }

    public void beginSession(int distance, VoxyDebug debug) {
        this.distance = distance;
        this.debug = debug;
        copies.clear();
        LogUtils.getLogger().info("[BE_LOD] Neo Voxy: detailDistance={}, debug={}", distance, debug);
    }

    private LiveTileReader reader;
    private boolean reported;
    // Sodium, vanilla block updates and the edit queue can request the same section in a tick.
    // Weak keys never pin a chunk; a missed edit notification cannot freeze an old model forever.
    private record Copy(long tick, TileModel model) {}
    private final WeakHashMap<BlockEntity, Copy> copies = new WeakHashMap<>();

    public void invalidate(BlockEntity entity) { copies.remove(entity); }

    @Override
    public Model capture(BlockEntity entity) {
        try {
            if (reader == null) reader = new LiveTileReader();
            var level = entity.getLevel();
            if (level == null || !reader.accepts(entity)) return null;
            long tick = level.getGameTime();
            var previous = copies.get(entity);
            if (previous != null && previous.tick == tick) return previous.model;
            Tiles tiles = reader.copy(entity);
            if (tiles == null) return null;
            var model = new TileModel(tiles, debug);
            copies.put(entity, new Copy(tick, model));
            return model;
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            if (!reported) LogUtils.getLogger().error("Could not capture LittleTiles model; retaining saved data", e);
            reported = true;
            return null;
        }
    }

    @Override
    public Model decode(byte[] payload) throws IOException {
        if (!(SnapshotCodec.decode(payload) instanceof Tiles tiles)) throw new IOException("Not a tile snapshot");
        return new TileModel(tiles.forCurrentSettings(), debug);
    }

    private static final Cache<DetailSnapshot.Material, Material> MATERIALS =
            CacheBuilder.newBuilder().maximumSize(8192).build();

    private static Material material(DetailSnapshot.Material source) {
        return MATERIALS.asMap().computeIfAbsent(source,
                m -> new Material(TileStates.resolve(m.state()), m.argb(), m.argb() == -1));
    }

    private static final class Quad {
        final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
    }
    private static final ThreadLocal<Quad> SCRATCH = ThreadLocal.withInitial(Quad::new);

    // Diagnostic material is a render-only substitution; the payload always contains real paint.
    private static final class Markers {
        static final Material SHELL = marker(0xff408aff), EXACT = marker(0xff25ef78), REDUCED = marker(0xffffae00);
        private static Material marker(int argb) {
            return new Material(Blocks.WHITE_CONCRETE.defaultBlockState(), argb, false);
        }
    }

    record TileModel(Tiles tiles, VoxyDebug debug) implements Model {
        TileModel(Tiles tiles) { this(tiles, VoxyDebug.OFF); }

        @Override public Material coarseMaterial() {
            if (tiles.representative() == null || tiles.boxes().isEmpty()) return null;
            return debug == VoxyDebug.OFF ? material(tiles.representative()) : Markers.SHELL;
        }

        private Material surface(DetailSnapshot.Box box) {
            if (debug == VoxyDebug.ALL) return tiles.approximate() ? Markers.REDUCED : Markers.EXACT;
            return material(box.material());
        }

        @Override public byte[] encode() throws IOException { return SnapshotCodec.encode(tiles); }

        @Override public void materials(Consumer<Material> sink) {
            for (var box : tiles.boxes()) sink.accept(surface(box));
        }

        @Override public void emit(VertexSink sink) {
            Quad q = SCRATCH.get();
            for (var box : tiles.boxes()) {
                Material material = surface(box);
                var tilt = box.tilt();
                var mesh = tilt == null ? null : tilt.mesh();
                for (TileFace face : TileFace.ALL) {
                    if (face.covered(box, tiles.boxes())) continue;
                    int index = face.ordinal();
                    Direction direction = Direction.from3DDataValue(index);
                    int end = mesh != null ? mesh.end(index) : tilt == null ? 1 : 2;
                    for (int part = mesh == null ? 0 : mesh.start(index); part < end; part++) {
                        if (!face.fill(box, part, q.x, q.y, q.z, q.u, q.v)) continue;
                        for (int i = 0; i < 4; i++) {
                            sink.vertex(material, direction, q.x[i], q.y[i], q.z[i], q.u[i], q.v[i]);
                        }
                    }
                }
            }
        }
    }
}

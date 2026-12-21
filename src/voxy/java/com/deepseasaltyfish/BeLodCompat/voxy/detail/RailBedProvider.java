package com.deepseasaltyfish.BeLodCompat.voxy.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Rail;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.detail.SnapshotCodec;
import com.deepseasaltyfish.BeLodCompat.detail.TileFace;
import com.deepseasaltyfish.BeLodCompat.detail.TileStates;
import me.cortex.voxy.api.SectionModelProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Function;

/** The saved value always describes the actual bed, never the current display override. */
public final class RailBedProvider implements SectionModelProvider {
    private final Function<BlockEntity, Rail> reader;

    public RailBedProvider(Function<BlockEntity, Rail> reader) { this.reader = reader; }

    @Override public boolean nativeLod() { return false; }

    @Override public Model capture(BlockEntity entity) {
        Rail rail = reader.apply(entity);
        return rail == null ? null : new Bed(rail);
    }

    @Override public Model decode(byte[] payload) throws IOException {
        if (!(SnapshotCodec.decode(payload) instanceof Rail rail)) throw new IOException("Not a rail snapshot");
        return new Bed(rail);
    }

    private static Material surface(String id) {
        if (ModConfigs.overrideIrRailBlock || id.isEmpty() || (ModConfigs.replaceIrIfAir && id.equals("minecraft:air"))) {
            id = ModConfigs.getValidatedOverrideId();
        }
        return id.equals("minecraft:air") ? null : new Material(TileStates.resolve(id), -1, true);
    }

    private record Bed(Rail rail, Material material, BlockPos dependency) implements Model {
        Bed(Rail rail) {
            this(rail, surface(rail.bed()), !ModConfigs.overrideIrRailBlock
                    && (rail.bed().isEmpty() || ModConfigs.getIrDataFromParentDirectly) ? rail.parent() : null);
        }

        @Override public Model resolve(Model other) {
            if (!(other instanceof Bed parent) || parent.rail.bed().isEmpty()) return this;
            return new Bed(rail, parent.material, null);
        }

        @Override public byte[] encode() throws IOException { return SnapshotCodec.encode(rail); }
        @Override public void materials(Consumer<Material> sink) { if (material != null) sink.accept(material); }
        @Override public void emit(VertexSink sink) {
            if (material == null) return;
            var box = DetailSnapshot.Box.of(0, rail.bottom(), 0, 256, rail.top(), 256, null);
            var quad = ModelQuad.LOCAL.get();
            for (TileFace face : TileFace.ALL) quad.emit(sink, material, face, box, 0);
        }
    }
}

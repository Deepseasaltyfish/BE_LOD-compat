package com.deepseasaltyfish.BeLodCompat.voxy.ir;

import cam72cam.immersiverailroading.tile.TileRail;
import cam72cam.immersiverailroading.tile.TileRailBase;
import cam72cam.mod.block.tile.TileEntity;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.Rail;
import com.deepseasaltyfish.BeLodCompat.voxy.detail.RailBedProvider;
import com.mojang.logging.LogUtils;
import me.cortex.voxy.api.SectionModelApi;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.Set;

public final class VoxyRailIntegration {
    public static void register(Set<Block> hosts) {
        SectionModelApi.register(ResourceLocation.fromNamespaceAndPath("be_lod_compat", "ir_beds"), hosts,
                new RailBedProvider(VoxyRailIntegration::capture));
        LogUtils.getLogger().info("[BE_LOD] Neo Voxy IR beds registered for {} blocks", hosts.size());
        var loader = VoxyRailIntegration.class.getClassLoader();
        try {
            Class.forName("cam72cam.immersiverailroading.render.rail.DistantRailRender", false, loader);
            LogUtils.getLogger().warn("[IR-Distant] Skipping duplicate IR renderer");
            return;
        } catch (ClassNotFoundException expected) { /* no built-in renderer */ }
        try {
            Class.forName("cam72cam.immersiverailroading.track.graph.TrackSingleGeometrySegment", false, loader);
            VoxyRenderPass.register();
        } catch (ClassNotFoundException | LinkageError | RuntimeException error) {
            LogUtils.getLogger().warn("[IR-Distant] No compatible graph renderer; keeping beds", error);
        }
    }

    // Main thread, no NBT re-serialization, chunk lookups or getParent() side effects.
    private static Rail capture(BlockEntity entity) {
        if (!(entity instanceof TileEntity tile) || !(tile.instance() instanceof TileRailBase rail)) return null;
        float height = rail.getBedHeight();
        if (!Float.isFinite(height)) return null;
        var parent = rail instanceof TileRail ? null : rail.getParentWithoutDamage();
        var stack = rail.railBedCache;
        if (rail instanceof TileRail main && main.info != null) stack = main.info.settings.railBed;
        String bed = "";
        if (stack != null) {
            if (stack.isEmpty()) bed = "minecraft:air";
            else if (stack.internal().getItem() instanceof BlockItem block) {
                bed = BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString();
            }
        }
        return Rail.ofHeight(height, bed, parent == null ? null : parent.internal().immutable());
    }
}

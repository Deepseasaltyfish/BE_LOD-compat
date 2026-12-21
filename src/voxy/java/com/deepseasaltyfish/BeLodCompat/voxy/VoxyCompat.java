package com.deepseasaltyfish.BeLodCompat.voxy;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.voxy.detail.LittleTilesProvider;
import com.mojang.logging.LogUtils;
import me.cortex.voxy.api.SectionModelApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.HashSet;
import java.util.Set;

@Mod(value = "be_lod_compat", dist = Dist.CLIENT)
public final class VoxyCompat {
    private static LittleTilesProvider provider;
    private static Set<Block> railHosts = Set.of();

    public VoxyCompat(IEventBus bus, ModContainer container) {
        ModConfigs.register(bus, container);
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> {
            if (provider != null) provider.beginSession(ModConfigs.voxyDetailDistance, ModConfigs.voxyDebug);
        });
        bus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(VoxyCompat::setup));
    }

    private static void setup() {
        try {
            Class.forName("me.cortex.voxy.api.SectionModelApi", false, VoxyCompat.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("BE LOD requires the Neo Voxy build with SectionModelApi, not stock Voxy", e);
        }
        if (ModList.get().isLoaded("distanthorizons")) {
            LogUtils.getLogger().info("[BE_LOD] Both LOD mods detected. Using only the Neo Voxy integration; DH settings are unchanged.");
        }
        var hosts = new HashSet<Block>();
        for (String name : new String[]{"tiles", "tiles_rendered", "tiles_ticking", "tiles_ticking_rendered"}) {
            BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("littletiles", name)).ifPresent(hosts::add);
        }
        if (!hosts.isEmpty()) {
            var tiles = new LittleTilesProvider();
            SectionModelApi.register(ResourceLocation.fromNamespaceAndPath("be_lod_compat", "littletiles"), hosts, tiles);
            provider = tiles;
            LogUtils.getLogger().info("[BE_LOD] Neo Voxy section models registered for {} LittleTiles blocks", hosts.size());
        }
        if (!ModList.get().isLoaded("immersiverailroading") || !ModList.get().isLoaded("universalmodcore")) return;
        var rails = new HashSet<Block>();
        for (String name : new String[]{"block_rail", "block_rail_gag"}) {
            BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("immersiverailroading", name)).ifPresent(rails::add);
        }
        if (rails.isEmpty()) return;
        try {
            // Neither an LT-only installation nor a build without graph jars links UMC classes.
            var adapter = Class.forName("com.deepseasaltyfish.BeLodCompat.voxy.ir.VoxyRailIntegration");
            adapter.getMethod("register", Set.class).invoke(null, rails);
            railHosts = Set.copyOf(rails);
        } catch (ReflectiveOperationException | LinkageError error) {
            LogUtils.getLogger().warn("[BE_LOD] Optional Neo Voxy IR integration unavailable", error);
        }
    }

    public static void changedRail(BlockEntity entity) {
        if (entity.getLevel() instanceof ClientLevel level && railHosts.contains(entity.getBlockState().getBlock())) {
            SectionModelApi.changed(level, entity.getBlockPos());
        }
    }

    public static void changed(BlockEntity entity) {
        if (provider == null || !(entity.getLevel() instanceof ClientLevel level) || !Minecraft.getInstance().isSameThread()) return;
        provider.invalidate(entity);
        SectionModelApi.changed(level, entity.getBlockPos());
    }
}

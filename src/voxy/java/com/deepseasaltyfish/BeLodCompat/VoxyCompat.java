package com.deepseasaltyfish.BeLodCompat;

import com.deepseasaltyfish.BeLodCompat.detail.LittleTilesProvider;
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
import net.neoforged.fml.common.Mod;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

import java.util.HashSet;

@Mod(value = "be_lod_compat", dist = Dist.CLIENT)
public final class VoxyCompat {
    private static LittleTilesProvider provider;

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
        var hosts = new HashSet<Block>();
        for (String name : new String[]{"tiles", "tiles_rendered", "tiles_ticking", "tiles_ticking_rendered"}) {
            BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("littletiles", name)).ifPresent(hosts::add);
        }
        if (hosts.isEmpty()) throw new IllegalStateException("No LittleTiles host blocks found");
        var tiles = new LittleTilesProvider();
        SectionModelApi.register(ResourceLocation.fromNamespaceAndPath("be_lod_compat", "littletiles"), hosts, tiles);
        provider = tiles;
        LogUtils.getLogger().info("[BE_LOD] Neo Voxy section models registered for {} LittleTiles blocks", hosts.size());
    }

    public static void changed(BlockEntity entity) {
        if (provider == null || !(entity.getLevel() instanceof ClientLevel level) || !Minecraft.getInstance().isSameThread()) return;
        provider.invalidate(entity);
        SectionModelApi.changed(level, entity.getBlockPos());
    }
}

package com.deepseasaltyfish.BeLodCompat.rail;

import com.deepseasaltyfish.BeLodCompat.BeLodCompat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;

import java.io.IOException;

/** This entry point must load without IR, including on LT-only installations. */
@EventBusSubscriber(modid = BeLodCompat.MODID, value = Dist.CLIENT)
public final class RailIntegration {
    private RailIntegration() {}

    static ShaderInstance bridgeShader;

    @SubscribeEvent
    public static void shaders(RegisterShadersEvent event) {
        if (!ModList.get().isLoaded("immersiverailroading") || !ModList.get().isLoaded("universalmodcore")) return;
        bridgeShader = null;
        try {
            var id = ResourceLocation.fromNamespaceAndPath(BeLodCompat.MODID, "rail_bridge");
            event.registerShader(new ShaderInstance(event.getResourceProvider(), id, DefaultVertexFormat.NEW_ENTITY),
                    shader -> bridgeShader = shader);
        } catch (IOException | RuntimeException error) {
            LogUtils.getLogger().warn("[IR-Distant] Vanilla rail bridge shader unavailable", error);
        }
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        if (!ModList.get().isLoaded("immersiverailroading") || !ModList.get().isLoaded("universalmodcore")) return;
        ClassLoader loader = RailIntegration.class.getClassLoader();
        try {
            Class.forName("cam72cam.immersiverailroading.render.rail.DistantRailRender", false, loader);
            LogUtils.getLogger().warn("[IR-Distant] IR has its own experimental renderer; skipping duplicate registration");
            return;
        } catch (ClassNotFoundException expected) {
            // Unmodified IR.
        }
        try {
            Class.forName("cam72cam.immersiverailroading.track.graph.TrackSingleGeometrySegment", false, loader);
            DistantRailDepth.register();
        } catch (ClassNotFoundException | LinkageError | RuntimeException ex) {
            LogUtils.getLogger().warn("[IR-Distant] Optional IR graph integration unavailable: {}", ex.toString());
        }
    }
}
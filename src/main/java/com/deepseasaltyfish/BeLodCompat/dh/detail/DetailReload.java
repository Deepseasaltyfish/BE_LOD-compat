package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.dh.mixin.render.LodQuadTreeAccessor;
import com.seibel.distanthorizons.core.api.internal.SharedApi;
import com.seibel.distanthorizons.core.level.ClientLevelModule;
import com.seibel.distanthorizons.core.level.DhClientLevel;
import com.seibel.distanthorizons.core.level.DhClientServerLevel;
import com.seibel.distanthorizons.core.render.CameraZoom;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientTickEvent;

public final class DetailReload {
    public static void tick(ClientTickEvent.Post event) {
        LiveTileUpdates.flush();
        var world = SharedApi.tryGetDhClientWorld();
        if (world == null) return;
        for (var level : world.getAllLoadedLevels()) {
            ClientLevelModule client = switch (level) {
                case DhClientLevel remote -> remote.clientside;
                case DhClientServerLevel local -> local.clientside;
                default -> null;
            };
            if (client == null) continue;
            var state = client.ClientRenderStateRef.get();
            if (state == null || state.quadtree == null) continue;
            var queue = ((LodQuadTreeAccessor)(Object)state.quadtree).belod$sectionsToReload();
            String dimension = level.getLevelWrapper().getDimensionName();
            DetailStore store = DetailStore.forLevel(dimension);
            if (store.sampleDistance()) {
                var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
                if (camera.isInitialized()) {
                    var pos = camera.getPosition();
                    var zoom = ModConfigs.zoomBoost && CameraZoom.INSTANCE.magnification > 1
                            ? CameraZoom.INSTANCE.copy() : null;
                    // DH already decides which columns are fine enough for models. Only exempt its
                    // zoom cone from our extra cap. Radius encloses a 64 x 64 region's four corners.
                    store.updateDistance(pos.x, pos.z, zoom == null ? null :
                            (cx, cz) -> zoom.coneIntersectsCircle(pos.x, pos.z, cx, cz, 32 * Math.sqrt(2)));
                }
            }
            if (ModConfigs.Session.debug() != ModConfigs.DebugMode.OFF || ModConfigs.debugLogging)
                store.observeZoom(dimension, CameraZoom.INSTANCE.magnification);
            store.drain(client::reloadPos, queue::add);
        }
    }
}

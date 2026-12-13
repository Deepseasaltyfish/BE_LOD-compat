package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.chunk.mixins.client.LodQuadTreeAccessor;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.seibel.distanthorizons.core.api.internal.SharedApi;
import com.seibel.distanthorizons.core.render.CameraZoom;
import com.seibel.distanthorizons.core.level.ClientLevelModule;
import com.seibel.distanthorizons.core.level.DhClientLevel;
import com.seibel.distanthorizons.core.level.DhClientServerLevel;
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
            if (ModConfigs.Session.debug() != ModConfigs.DebugMode.OFF || ModConfigs.debugLogging)
                store.observeZoom(dimension, CameraZoom.INSTANCE.magnification);
            store.drain(client::reloadPos, queue::add);
        }
    }
}

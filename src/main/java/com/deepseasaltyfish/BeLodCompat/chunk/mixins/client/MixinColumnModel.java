package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailRenderer;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.AdjacentColumnSets;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnModel;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ColumnModel.class, remap = false)
public abstract class MixinColumnModel {
    @Inject(method = "addModelQuadsToBuilder", at = @At("HEAD"), cancellable = true)
    private static void belod$draw(LodQuadBuilder builder, IClientLevelWrapper level, BlockRenderSet set,
                                   boolean textures, boolean normalColors, short x, short y, short z, short height,
                                   int worldX, int worldZ, int color, byte material, byte sky, byte light,
                                   long top, long bottom, BlockRenderSet topSet, BlockRenderSet bottomSet,
                                   ColumnRenderView[] adjacent, AdjacentColumnSets adjacentSets,
                                   boolean[] hidden, byte[] sideLights, CallbackInfo ci) {
        if (ModConfigs.Session.DETAILS && DetailRenderer.draw(builder, level, set, textures, normalColors,
                x, y, z, height, worldX, worldZ, color, material, sky, light, adjacent, adjacentSets)) ci.cancel();
    }
}

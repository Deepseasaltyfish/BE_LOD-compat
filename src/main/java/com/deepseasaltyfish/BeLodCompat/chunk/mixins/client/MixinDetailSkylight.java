package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailLighting;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.transformers.FullDataToRenderDataTransformer;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Only change the render copy, not the persisted DH skylight, shared state opacity or cave lookahead. */
@Mixin(value = FullDataToRenderDataTransformer.class, remap = false)
public abstract class MixinDetailSkylight {
    @ModifyExpressionValue(method = "setRenderColumnView", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/seibel/distanthorizons/core/util/FullDataPointUtil;getSkyLight(J)I"))
    private static int belod$sky(int sky, @Local(argsOnly = true) IClientLevelWrapper level,
            @Local(argsOnly = true) boolean models, @Local(argsOnly = true) FullDataSourceV2 source,
            @Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 1) int z,
            @Local(argsOnly = true) LongArrayList column, @Local(name = "fullDataIndex") int index) {
        if (sky != 0 || index == 0 || !models || !ModConfigs.Session.DETAILS || !ModConfigs.Session.SKYLIGHT) return sky;
        return DetailLighting.throughTiles(level, source, x, z, column, index);
    }
}
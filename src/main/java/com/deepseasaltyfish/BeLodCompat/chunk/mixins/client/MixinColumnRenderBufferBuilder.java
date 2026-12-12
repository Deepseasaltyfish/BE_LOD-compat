package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailRenderer;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.seibel.distanthorizons.core.dataObjects.render.ColumnRenderSource;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.ColumnRenderBufferBuilder;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ColumnRenderBufferBuilder.class, remap = false)
public abstract class MixinColumnRenderBufferBuilder {
    // DH has already selected the model/water/box branch. Replace only the box's texture IDs;
    // the holder's USE_LOD_COLOR faces preserve API paint, unlike a replacement render set.
    @ModifyExpressionValue(method = "makeLodRenderData", at = @At(value = "FIELD",
            target = "Lcom/seibel/distanthorizons/core/dataObjects/render/textures/BlockRenderSet;faceTileIds:[S"))
    private static short[] belod$boxTextures(short[] original, @Local(argsOnly = true) ColumnRenderSource source,
            @Local(argsOnly = true) IClientLevelWrapper level, @Local(name = "faceSet") BlockRenderSet faces,
            @Local(name = "modelSet") BlockRenderSet model, @Local(name = "data") long data,
            @Local(name = "relX") int relX, @Local(name = "relZ") int relZ) {
        if (!ModConfigs.Session.DETAILS || model != null || faces.blockState == null
                || !faces.blockState.allowApiModelOverride()) return original;
        return DetailRenderer.boxTextures(original, faces.blockState.getSerialString(), level, source.pos,
                source.getDataDetailLevel(), relX, relZ, data);
    }
}

package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailFoliage;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodQuadBuilder;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(value = LodRenderSection.class, remap = false)
public abstract class MixinFoliageBuild {
    @Shadow @Final public long pos;

    // DH closes each FullDataSourceV2 before drawing. Both steps run in this call.
    @WrapMethod(method = "getAndBuildRenderData")
    private LodQuadBuilder belod$withFoliage(Operation<LodQuadBuilder> original) {
        if (!ModConfigs.Session.DETAILS || DhSectionPos.getDetailLevel(pos) != DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL)
            return original.call();
        try (var ignored = DetailFoliage.begin(pos)) {
            return original.call();
        }
    }
}

package com.deepseasaltyfish.BeLodCompat.voxy.mixin;

import com.deepseasaltyfish.BeLodCompat.voxy.VoxyCompat;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "cam72cam.mod.block.tile.TileEntity", remap = false)
public abstract class VoxyRailMixin {
    // Wait for readUpdate(renderBed), which runs after loadAdditional.
    @Inject(method = "handleUpdateTag", at = @At("RETURN"), require = 0)
    private void belod$railChanged(CallbackInfo ci) {
        VoxyCompat.changedRail((BlockEntity)(Object)this);
    }
}

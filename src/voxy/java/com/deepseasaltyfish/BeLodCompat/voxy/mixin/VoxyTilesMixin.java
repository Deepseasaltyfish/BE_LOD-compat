package com.deepseasaltyfish.BeLodCompat.voxy.mixin;

import com.deepseasaltyfish.BeLodCompat.voxy.VoxyCompat;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "team.creative.littletiles.common.block.entity.BETiles", remap = false)
public abstract class VoxyTilesMixin {
    // Initial NBT can precede setLevel. Neo Voxy coalesces all notifications for a section.
    @Inject(method = {"setLevel(Lnet/minecraft/world/level/Level;)V",
            "loadAdditional(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup$Provider;)V",
            "handleUpdate(Lnet/minecraft/nbt/CompoundTag;Z)V", "updateTiles(ZZ)V"}, at = @At("RETURN"), require = 1)
    private void belod$queueModelUpdate(CallbackInfo ci) {
        VoxyCompat.changed((BlockEntity)(Object)this);
    }
}

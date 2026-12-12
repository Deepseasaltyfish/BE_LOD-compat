package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailStore;
import com.deepseasaltyfish.BeLodCompat.detail.LiveTileUpdates;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "team.creative.littletiles.common.block.entity.BETiles", remap = false)
public abstract class MixinBETiles {
    @Inject(method = "updateTiles(ZZ)V", at = @At("RETURN"), require = 0)
    private void belod$edited(boolean updateNeighbour, boolean rebuildFaces, CallbackInfo ci) {
        if (ModConfigs.Session.DETAILS) LiveTileUpdates.changed((BlockEntity)(Object)this);
    }

    // CreativeCore also sends updates outside the vanilla ClientboundBlockEntityDataPacket path.
    @Inject(method = "handleUpdate(Lnet/minecraft/nbt/CompoundTag;Z)V", at = @At("RETURN"), require = 0)
    private void belod$update(CompoundTag tag, boolean chunkUpdate, CallbackInfo ci) {
        if (!ModConfigs.Session.DETAILS || chunkUpdate) return;
        BlockEntity be = (BlockEntity)(Object)this;
        var level = be.getLevel();
        if (level != null && level == Minecraft.getInstance().level) {
            if (DetailStore.forLevel(level.dimension().location().toString()).capture(be.getBlockPos(), tag, true, false)) {
                LiveTileUpdates.received(be.getBlockPos());
            }
        }
    }
}

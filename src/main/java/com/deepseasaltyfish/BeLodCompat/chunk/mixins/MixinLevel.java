package com.deepseasaltyfish.BeLodCompat.chunk.mixins;

import com.deepseasaltyfish.BeLodCompat.detail.DetailStore;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.common.cache.IRBlockDataCache;
import com.deepseasaltyfish.BeLodCompat.common.cache.LTBlockDataCache;
import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Level.class)
public abstract class MixinLevel {
    // NeoForge provides both states here, after a successful write. Don't read the world on every setBlock.
    @Inject(method = "markAndNotifyBlock", at = @At("HEAD"), remap = false)
    private void onBlockChanged(BlockPos pos, LevelChunk chunk, BlockState oldState, BlockState newState,
                                int flags, int recursionLeft, CallbackInfo ci) {
        if (!oldState.hasBlockEntity() || oldState.getBlock() == newState.getBlock()) return;
        String oldId = BuiltInRegistries.BLOCK.getKey(oldState.getBlock()).toString();
        boolean littleTiles = BlockDataUtil.isLtState(oldId);
        if (!littleTiles && !BlockDataUtil.isIrState(oldId)) return;

        String dimension = ((Level) (Object) this).dimension().location().toString();
        String newId = BuiltInRegistries.BLOCK.getKey(newState.getBlock()).toString();
        if (ModConfigs.Session.DETAILS) {
            if (!(littleTiles ? BlockDataUtil.isLtState(newId) : BlockDataUtil.isIrState(newId))) {
                DetailStore.forLevel(dimension).remove(pos);
            }
            return;
        }
        if (littleTiles) {
            if (!BlockDataUtil.isLtState(newId)) LTBlockDataCache.removeAt(pos, dimension);
        } else if (!BlockDataUtil.isIrState(newId)) {
            IRBlockDataCache.removeAt(pos, dimension);
        }
    }
}

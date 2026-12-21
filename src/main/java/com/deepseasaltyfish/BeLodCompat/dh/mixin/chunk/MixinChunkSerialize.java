package com.deepseasaltyfish.BeLodCompat.dh.mixin.chunk;

import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkSerializer.class)
public class MixinChunkSerialize {
    @Inject(method = "write", at = @At("RETURN"))
    private static void onChunkWrite(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<CompoundTag> cir) {
        // Vanilla has already serialized the block entities, including any still packed as NBT.
        BlockDataUtil.readChunkTags(cir.getReturnValue(), level.dimension().location().toString());
    }

    @Inject(method = "read", at = @At("RETURN"))
    private static void onChunkRead(ServerLevel level, PoiManager poiManager, RegionStorageInfo regionStorageInfo,
                                    ChunkPos chunkPos, CompoundTag tag, CallbackInfoReturnable<ProtoChunk> cir) {
        if (cir.getReturnValue() != null) {
            BlockDataUtil.readChunkTags(tag, level.dimension().location().toString());
        }
    }
}

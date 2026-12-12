package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class MixinClientPacketListener {
    @Shadow public abstract ClientLevel getLevel();

    // RETURN runs only on the game thread, after ensureRunningOnSameThread has rescheduled the packet.
    @Inject(method = "handleBlockEntityData", at = @At("RETURN"))
    private void onReceiveBlockEntity(ClientboundBlockEntityDataPacket packet, CallbackInfo ci) {
        BlockDataUtil.readPacketTag(packet.getType(), packet.getTag(), packet.getPos(), getLevel().dimension().location().toString());
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("RETURN"))
    private void onChunkLoad(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        String dimension = getLevel().dimension().location().toString();
        packet.getChunkData().getBlockEntitiesTagsConsumer(packet.getX(), packet.getZ()).accept(
                (pos, type, tag) -> BlockDataUtil.readPacketTag(type, tag, pos, dimension));
    }
}

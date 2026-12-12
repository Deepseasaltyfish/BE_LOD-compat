package com.deepseasaltyfish.BeLodCompat.common;

import com.deepseasaltyfish.BeLodCompat.common.cache.IRBlockDataCache;
import com.deepseasaltyfish.BeLodCompat.common.cache.LTBlockDataCache;
import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
import com.deepseasaltyfish.BeLodCompat.util.DebugLogger;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiChunkProcessingEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.registries.BuiltInRegistries;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

public class BlockStateReplacer extends DhApiChunkProcessingEvent {
    private static final DebugLogger LOGGER = DebugLogger.getLogger(BlockStateReplacer.class);
    private static final AtomicBoolean DEAD = new AtomicBoolean(false);
    @Override
    public void blockOrBiomeChangedDuringChunkProcessing(DhApiEventParam<EventParam> e)
    {
        if (DEAD.get()) return;

        String serial = e.value.currentBlock.getSerialString();
        boolean littleTiles = BlockDataUtil.isLtState(serial);
        if (!littleTiles && !BlockDataUtil.isIrState(serial)) return;

        BlockPos pos = new BlockPos(
                (e.value.chunkX << 4) + e.value.relativeBlockPosX,
                e.value.blockPosY,
                (e.value.chunkZ << 4) + e.value.relativeBlockPosZ
        );

        String dimName = e.value.levelWrapper.getDimensionName();
        BlockState state = littleTiles ? LTBlockDataCache.getBlockStateAt(pos, dimName)
                : IRBlockDataCache.getBlockStateAt(pos, dimName);

        if (state == null) {
            state = Blocks.PURPLE_CONCRETE.defaultBlockState();//TODO: make this a debug config option
            LOGGER.debug("Found null state at {} in replacer", pos);
        }
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());

        try {
            IDhApiBlockStateWrapper wrapper = DhApi.Delayed.wrapperFactory
                    .getDefaultBlockStateWrapper(id.toString(), e.value.levelWrapper);
            e.value.setBlockOverride(wrapper);
        } catch (IOException ex) {
            LOGGER.error("DH cant package {}", id, ex);
            if (!DEAD.getAndSet(true)) {
                DhApi.events.unbind(DhApiChunkProcessingEvent.class, this.getClass());
            }
        }
    }
}
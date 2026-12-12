package com.deepseasaltyfish.BeLodCompat.common;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockStateWrapperCreatedEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.core.util.LodUtil;

public class BlockStateOpacityReplacer extends DhApiBlockStateWrapperCreatedEvent {
    @Override
    public void blockStateWrapperCreated(DhApiEventParam<EventParam> eventParam) {
        EventParam param = eventParam.value;
        String state = param.getBlockStateWrapper().getSerialString();
        if (ModConfigs.Session.DETAILS) {
            if (BlockDataUtil.isLtState(state) || BlockDataUtil.isIrState(state)) {
                param.setAllowApiModelOverride(true);
                param.setAllowApiColorOverride(true);
                param.setOpacity(LodUtil.BLOCK_FULLY_OPAQUE);
            }
            return;
        }
        if (BlockDataUtil.isLtState(state)) {
            param.setOpacity(LodUtil.BLOCK_FULLY_OPAQUE);
        }
        // Old LODs store the replacement material, not the LT holder.
        param.setAllowApiColorOverride(true);
    }
}

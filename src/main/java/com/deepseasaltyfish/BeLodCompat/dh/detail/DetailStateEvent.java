package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockStateWrapperCreatedEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.core.util.LodUtil;

public class DetailStateEvent extends DhApiBlockStateWrapperCreatedEvent {
    @Override
    public void blockStateWrapperCreated(DhApiEventParam<EventParam> eventParam) {
        EventParam param = eventParam.value;
        String state = param.getBlockStateWrapper().getSerialString();
        if (BlockDataUtil.isLtState(state) || BlockDataUtil.isIrState(state)) {
            param.setAllowApiModelOverride(true);
            param.setAllowApiColorOverride(true);
            param.setOpacity(LodUtil.BLOCK_FULLY_OPAQUE);
        }
    }
}

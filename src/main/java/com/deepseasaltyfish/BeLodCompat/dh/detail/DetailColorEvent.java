package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockColorOverrideEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;

public class DetailColorEvent extends DhApiBlockColorOverrideEvent {
    @Override
    public void onBlockColorOverridden(DhApiEventParam<EventParam> eventParam) {
        DetailMaterials.representativeColor(eventParam.value);
    }
}

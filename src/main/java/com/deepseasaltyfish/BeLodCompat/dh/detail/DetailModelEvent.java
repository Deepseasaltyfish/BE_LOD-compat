package com.deepseasaltyfish.BeLodCompat.dh.detail;

import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockModelOverrideEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.objects.render.DhApiModelQuad;
import com.seibel.distanthorizons.coreapi.util.TextureUtil;

import java.util.Arrays;

/** DH caches this per state, not per position. Never put actual BE geometry here. */
public final class DetailModelEvent extends DhApiBlockModelOverrideEvent {
    static final int LT_HEIGHT = 119, IR_HEIGHT = 137;

    @Override
    public void onBlockModelOverridden(DhApiEventParam<EventParam> event) {
        EventParam param = event.value;
        String state = param.getBlockStateWrapper().getSerialString();
        boolean tiles = BlockDataUtil.isLtState(state);
        if (!tiles && !BlockDataUtil.isIrState(state)) return;
        param.clearQuads();
        // Distinct internal planes keep DH's content dedup from aliasing normal blocks or hiding their faces.
        float y = (tiles ? LT_HEIGHT : IR_HEIGHT) / 256f;
        float[] xs = {0, 0, 1, 1}, zs = {0, 1, 1, 0};
        int[] white = new int[TextureUtil.TEXTURE_WIDTH_AND_HEIGHT * TextureUtil.TEXTURE_WIDTH_AND_HEIGHT];
        Arrays.fill(white, -1);
        param.addQuad(new DhApiModelQuad(xs, new float[]{y, y, y, y}, zs, xs, zs, white, null));
    }
}

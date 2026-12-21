package com.deepseasaltyfish.BeLodCompat.dh;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailColorEvent;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailModelEvent;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailReload;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailStateEvent;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockColorOverrideEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockModelOverrideEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockStateWrapperCreatedEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(DhCompat.MODID)
public class DhCompat {
    public static final String MODID = "be_lod_compat";

    public DhCompat(IEventBus modEventBus, ModContainer container) {
        ModConfigs.register(modEventBus, container);
        modEventBus.addListener(this::commonSetup);
        modEventBus.addListener(this::onClientSetup);
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        // Keep the original LT/IR holder in DH, including for coarse and merged runs.
        DhApi.events.bind(DhApiBlockStateWrapperCreatedEvent.class, new DetailStateEvent());
        DhApi.events.bind(DhApiBlockColorOverrideEvent.class, new DetailColorEvent());
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        DhApi.events.bind(DhApiBlockModelOverrideEvent.class, new DetailModelEvent());
        NeoForge.EVENT_BUS.addListener(DetailReload::tick);
    }
}

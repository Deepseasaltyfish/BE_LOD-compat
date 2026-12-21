package com.deepseasaltyfish.BeLodCompat.dh.chunk;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.dh.DhCompat;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailStore;
import com.deepseasaltyfish.BeLodCompat.dh.util.BlockDataUtil;
import com.deepseasaltyfish.BeLodCompat.dh.util.WorldPathUtil;
import com.seibel.distanthorizons.api.enums.config.EDhApiWorldCompressionMode;
import com.seibel.distanthorizons.core.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

@EventBusSubscriber(modid = DhCompat.MODID)
public class ChunkEventHandler {

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (!(event.getChunk() instanceof LevelChunk chunk)) return;
        Level level = chunk.getLevel();
        // Existing chunks arrive through ChunkSerializer.read; client chunks through their packet.
        // Only newly generated chunks may have block entities with no serialized input.
        if (level.isClientSide() || !event.isNewChunk()) return;
        String dimName = level.dimension().location().toString();
        chunk.getBlockEntities().forEach((pos, be) -> {
            String id = BlockDataUtil.supportedEntityId(be.getType());
            if (id == null) return;
            CompoundTag tag = be.saveWithFullMetadata(level.registryAccess());
            BlockDataUtil.tryExtractBlockData(id, tag, pos, dimName);
        });
    }

    @SubscribeEvent
    @OnlyIn(Dist.CLIENT)
    public static void onClientDisconnect(ClientPlayerNetworkEvent.LoggingOut event) {
        WorldPathUtil.setCachedServerIp(null);
        pendingLevel = null;
        clientWorldOpen = remoteLoggedIn = remoteIdentified = false;
        if (Minecraft.getInstance().getSingleplayerServer() == null) DetailStore.clear();
    }

    @SubscribeEvent
    public static void onWorldUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof Level level)) return;
        // Integrated server and client share a store. Only the server owns its lifetime.
        if (!level.isClientSide() || remoteLoggedIn) DetailStore.unload(level.dimension().location().toString());
        if (pendingLevel == level) pendingLevel = null;
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        DetailStore.clear();
    }

    @OnlyIn(Dist.CLIENT)
    private static void checkDhCompressionMode() {
        EDhApiWorldCompressionMode mode = Config.Common.LodBuilding.worldCompression.get();
        if (mode == EDhApiWorldCompressionMode.VISUALLY_EQUAL && Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.sendSystemMessage(
                    Component.literal(
                            "[BeLodCompat] Warning: Distant Horizons compression mode is set to VISUALLY_EQUAL. " +
                                    "For correct LittleTiles colors, please change it to MERGE_SAME_BLOCKS in DH config."
                    )
            );
        }
    }

    private static boolean clientWorldOpen, remoteLoggedIn, remoteIdentified;

    private static void openDetails(Level level) {
        if (!ModConfigs.Session.PERSIST) return;
        String dim = level.dimension().location().toString();
        Path root = WorldPathUtil.getWorldRootPath(level);
        if (!level.isClientSide()) root = root.resolve("belodcompat");
        // Include namespace and full path, without treating either as a filesystem component.
        String name = UUID.nameUUIDFromBytes(dim.getBytes(StandardCharsets.UTF_8)).toString();
        // Retain only vanilla's asynchronous scanner, never a Level or a live chunk.
        var scanner = level instanceof ServerLevel server && !server.getServer().isDedicatedServer()
                ? server.getChunkSource().chunkScanner() : null;
        DetailStore.forLevel(dim).open(root.resolve("details").resolve(name + ".db"), scanner);
    }

    private static Level pendingLevel;

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (!(event.getLevel() instanceof Level level)) return;
        if (!level.isClientSide()) {
            if (level.getServer() != null) openDetails(level);
            return;
        }
        if (!clientWorldOpen) {
            ModConfigs.Session.beginClientWorld();
            clientWorldOpen = true;
        }
        if (Minecraft.getInstance().getSingleplayerServer() == null) {
            if (remoteIdentified) openDetails(level);
            else if (!remoteLoggedIn) pendingLevel = level;
        }
    }

    @SubscribeEvent
    @OnlyIn(Dist.CLIENT)
    public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        var mc = Minecraft.getInstance();
        remoteLoggedIn = mc.getSingleplayerServer() == null;
        if (remoteLoggedIn && event.getConnection().getRemoteAddress() instanceof java.net.InetSocketAddress address) {
            var server = mc.getCurrentServer();
            WorldPathUtil.setCachedServerIp(WorldPathUtil.serverKey(server == null ? null : server.ip, address));
            remoteIdentified = true;
            if (pendingLevel != null) openDetails(pendingLevel);
        }
        pendingLevel = null;
        checkDhCompressionMode();
    }
}

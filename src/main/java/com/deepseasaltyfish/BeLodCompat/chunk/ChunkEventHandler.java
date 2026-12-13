package com.deepseasaltyfish.BeLodCompat.chunk;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailStore;
import com.deepseasaltyfish.BeLodCompat.BeLodCompat;
import com.deepseasaltyfish.BeLodCompat.common.DataBaseCache;
import com.deepseasaltyfish.BeLodCompat.common.cache.IRBlockDataCache;
import com.deepseasaltyfish.BeLodCompat.common.cache.LTBlockDataCache;
import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
import com.deepseasaltyfish.BeLodCompat.util.DatabaseManager;
import com.deepseasaltyfish.BeLodCompat.util.DebugLogger;
import com.deepseasaltyfish.BeLodCompat.util.WorldPathUtil;
import com.seibel.distanthorizons.api.enums.config.EDhApiWorldCompressionMode;
import com.seibel.distanthorizons.core.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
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

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@EventBusSubscriber(modid = BeLodCompat.MODID)
public class ChunkEventHandler {

    private static final DebugLogger LOGGER = DebugLogger.getLogger(ChunkEventHandler.class);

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
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (ModConfigs.Session.DETAILS) return;
        if (!(event.getChunk() instanceof LevelChunk chunk)) return;
        Level level = chunk.getLevel();
        if (level.isClientSide()) return;
        String dimName = level.dimension().location().toString();
        ChunkPos pos = chunk.getPos();
        LTBlockDataCache.removeChunkInMemory(pos, dimName);
        IRBlockDataCache.removeChunkInMemory(pos, dimName);
    }

    @SubscribeEvent
    @OnlyIn(Dist.CLIENT)
    public static void onClientDisconnect(ClientPlayerNetworkEvent.LoggingOut event) {
        WorldPathUtil.setCachedServerIp(null);
        pendingLevel = null;
        pendingDimName = null;
        clientWorldOpen = remoteLoggedIn = remoteIdentified = false;
        if (ModConfigs.Session.DETAILS) {
            if (Minecraft.getInstance().getSingleplayerServer() == null) DetailStore.clear();
            return;
        }
        IRBlockDataCache.clearAll();
        LTBlockDataCache.clearAll();
        levelDbMap.values().forEach(DatabaseManager::close);
        levelDbMap.clear();
        LOGGER.info("Disconnected, cleared all block data Cache and closed all DB connections");
    }

    @SubscribeEvent
    public static void onWorldUnload(LevelEvent.Unload event) {
        Level level = (Level) event.getLevel();
        String dimName = level.dimension().location().toString();
        if (ModConfigs.Session.DETAILS) {
            // Integrated server and client share the same store. Only the server owns its lifetime.
            if (!level.isClientSide() || remoteLoggedIn) DetailStore.unload(dimName);
            if (pendingLevel == level) pendingLevel = null;
            return;
        }
        Path dbFile = levelDbMap.remove(dimName);
        if (dbFile != null) {
            DatabaseManager.close(dbFile);
            IRBlockDataCache.clearForDimension(dimName);
            LTBlockDataCache.clearForDimension(dimName);
            LOGGER.info("Closed database and cleared cache for dimension: {}", dimName);
        } else {
            LOGGER.info("No stored dbFile for dimension: {}", dimName);
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        DetailStore.clear();
        levelDbMap.values().forEach(DatabaseManager::close);
        levelDbMap.clear();
        LOGGER.info("Server stopped, closed all remaining DB connections");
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

    private static Level pendingLevel = null;
    private static String pendingDimName = null;
    private static final ConcurrentHashMap<String, Path> levelDbMap = new ConcurrentHashMap<>();

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        Level level = (Level) event.getLevel();
        if (!level.isClientSide() && level.getServer() == null) return;
        if (ModConfigs.Session.DETAILS) {
            if (level.isClientSide() && !clientWorldOpen) {
                ModConfigs.Session.beginClientWorld();
                clientWorldOpen = true;
            }
            if (!level.isClientSide()) openDetails(level);
            else if (Minecraft.getInstance().getSingleplayerServer() == null) {
                if (remoteIdentified) openDetails(level);
                else if (!remoteLoggedIn) pendingLevel = level;
            }
            return;
        }

        if (level.isClientSide() && Minecraft.getInstance().getSingleplayerServer() == null) {
            pendingLevel = level;
            pendingDimName = level.dimension().location().getPath().replace('/', '_');
            LOGGER.debug("Database open delayed for multiplayer client");
            return;
        }

        Path dbFile = getDbFileForLevel(level);
        if (dbFile == null) return;

        openDatabase(level, dbFile);
        if (level.isClientSide()) checkDhCompressionMode();
    }

    @SubscribeEvent
    @OnlyIn(Dist.CLIENT)
    public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        String sanitizedIp;
        java.net.SocketAddress remoteAddr = event.getConnection().getRemoteAddress();
        if (remoteAddr instanceof java.net.InetSocketAddress addr) {
            var server = Minecraft.getInstance().getCurrentServer();
            sanitizedIp = WorldPathUtil.serverKey(server == null ? null : server.ip, addr);
        } else {
            sanitizedIp = "singleplayer_local";//will not be used truly
        }
        if (ModConfigs.Session.DETAILS) {
            remoteLoggedIn = Minecraft.getInstance().getSingleplayerServer() == null;
            remoteIdentified = remoteLoggedIn && remoteAddr instanceof java.net.InetSocketAddress;
            if (remoteIdentified) {
                WorldPathUtil.setCachedServerIp(sanitizedIp);
                if (pendingLevel != null) openDetails(pendingLevel);
            }
            pendingLevel = null;
            checkDhCompressionMode();
            return;
        }
        WorldPathUtil.setCachedServerIp(sanitizedIp);

        if (pendingLevel != null && pendingDimName != null) {
            Path dbFile = getDbFileForLevel(pendingLevel);
            if (dbFile != null) {
                openDatabase(pendingLevel, dbFile);
                LOGGER.info("Database opened after login");
                if (pendingLevel.isClientSide()) checkDhCompressionMode();
            }
            pendingLevel = null;
            pendingDimName = null;
        }
    }

    private static Path getDbFileForLevel(Level level) {
        Path worldRoot = WorldPathUtil.getWorldRootPath(level);
        String dimName = level.dimension().location().getPath().replace('/', '_');
        Path dbFile;
        boolean isMultiplayerClient = worldRoot.toString().contains("belodcompat_servers");
        if (isMultiplayerClient) {
            dbFile = worldRoot.resolve(dimName + ".db");
        } else {
            Path dbRoot = worldRoot.resolve("belodcompat");
            dbFile = dbRoot.resolve(dimName + ".db");
            try {
                java.nio.file.Files.createDirectories(dbRoot);
            } catch (IOException e) {
                LOGGER.error("Failed to create database directory", e);
                return null;
            }
        }
        LOGGER.info("getDbFileForLevel: level={}, worldRoot={}, dimName={}, result={}", level, worldRoot, dimName, dbFile);
        return dbFile;
    }

    public static Path getDbFileForDimension(String dimName) {
        return levelDbMap.get(dimName);
    }

    private static void openDatabase(Level level, Path dbFile) {
        LOGGER.info("openDatabase called with dbFile: {}", dbFile);
        DatabaseManager.open(dbFile);
        DataBaseCache.initTable(dbFile);
        levelDbMap.put(level.dimension().location().toString(), dbFile);
    }
}
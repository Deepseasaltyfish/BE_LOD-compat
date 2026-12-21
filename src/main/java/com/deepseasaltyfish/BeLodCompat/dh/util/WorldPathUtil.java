package com.deepseasaltyfish.BeLodCompat.dh.util;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.fml.loading.FMLPaths;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Locale;

public class WorldPathUtil {
    private static String cachedServerIp = null;

    // getHostString() on a resolved socket may use a previously cached reverse-DNS name.
    // Keep the endpoint typed in the server list (including virtual hosts and SRV aliases).
    @OnlyIn(Dist.CLIENT)
    public static String serverKey(String entered, InetSocketAddress remote) {
        String host = remote.getAddress() == null ? remote.getHostString() : remote.getAddress().getHostAddress();
        int port = remote.getPort();
        if (entered != null && !entered.isBlank()) {
            var address = net.minecraft.client.multiplayer.resolver.ServerAddress.parseString(entered.trim());
            String configured = address.getHost();
            if (!configured.isBlank() && !configured.equals("server.invalid")) {
                host = configured;
                port = address.getPort();
            }
        }
        return host.toLowerCase(Locale.ROOT).replace(':', '_').replace('/', '_').replace('\\', '_') + "_" + port;
    }

    public static void setCachedServerIp(String ip) {
        cachedServerIp = ip;
    }

    /**
     * Returns the root directory for world-specific data (database files).
     * For singleplayer: returns the save folder path (e.g. .minecraft/saves/WorldName/)
     * For multiplayer (client): returns .minecraft/belodcompat_servers/<server_ip>/ (without extra subfolder)
     * For dedicated server: returns the server's world save root (via Level.getServer().getWorldPath)
     *
     * @param level the current level (world)
     * @return the root path for storing per-world data
     */
    public static Path getWorldRootPath(Level level) {
        if (!level.isClientSide()) {
            // Dedicated server side
            return level.getServer().getWorldPath(LevelResource.ROOT);
        }
        return getClientWorldRootPath();
    }

    @OnlyIn(Dist.CLIENT)
    private static Path getClientWorldRootPath() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) {
            return mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT);
        }
        String serverIp = cachedServerIp;
        if (serverIp == null && mc.getCurrentServer() != null) {
            serverIp = mc.getCurrentServer().ip;
        }
        if (serverIp != null) {
            String sanitizedIp = serverIp.replace(':', '_').replace('/', '_').replace('\\', '_');
            return FMLPaths.GAMEDIR.get().resolve("belodcompat_servers").resolve(sanitizedIp);
        }
        // Final fallback
        return FMLPaths.GAMEDIR.get().resolve("belodcompat_servers").resolve("can_not_resolve");
    }
}
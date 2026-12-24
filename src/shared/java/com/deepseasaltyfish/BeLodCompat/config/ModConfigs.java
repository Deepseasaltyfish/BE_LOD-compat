package com.deepseasaltyfish.BeLodCompat.config;

import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Register identical schemas in both artifacts: switching backend must not erase the other one's keys. */
public final class ModConfigs {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String COMMON = "be_lod_compat-common.toml", CLIENT = "be_lod_compat-client.toml";
    private ModConfigs() {}

    public enum DebugMode { OFF, PENDING, ALL }
    public enum VoxyDebug { OFF, ALL }

    public static volatile boolean debugLogging;
    public static volatile int detailMaxBoxes = 48, detailCacheMiB = 256, detailPreviewMiB = 32;
    public static volatile boolean detailTransforms = true, detailPersistence = true;
    public static volatile boolean overrideIrRailBlock, getIrDataFromParentDirectly, replaceIrIfAir;
    private static volatile String overrideIrRailBlockId = "minecraft:soul_sand";

    public static volatile boolean zoomBoost = true;
    public static volatile int dhDetailDistance, voxyDetailDistance = 384;
    public static volatile VoxyDebug voxyDebug = VoxyDebug.OFF;
    public static volatile DebugMode dhDebug = DebugMode.OFF;
    public static volatile boolean detailTextureAlpha = true, detailSkylight = true;
    public static volatile boolean distantRailModels = true, distantRailVanillaBridge = true;
    public static volatile boolean distantIrisModels = true, distantStockModels = true;
    public static volatile boolean distantRailDebug, distantStockDebug;
    public static volatile int distantRailStartPercent = 50, distantStockStartPercent = 80, distantStockDistance = 256;

    public static void register(IEventBus bus, ModContainer container) {
        define(FMLPaths.CONFIGDIR.get(), (type, file, spec, apply) -> bind(bus, container, type, file, spec, apply));
    }

    @FunctionalInterface
    interface Registrar {
        void register(ModConfig.Type type, String file, ModConfigSpec spec, Runnable apply);
    }

    static void define(Path dir, Registrar registrar) {
        boolean migrate = !Files.exists(dir.resolve(CLIENT));
        boolean migrateCommon = !Files.exists(dir.resolve(COMMON));
        var old = migrate || migrateCommon ? readLegacy(dir.resolve("belodcompat.cfg")) : new Properties();
        var common = new ModConfigSpec.Builder();
        var source = migrateCommon ? old : new Properties();
        var logging = common.comment("Enable diagnostic logs.").define("debugLogging", flag(source, "debugLogging", false));
        common.push("littleTiles");
        var boxes = common.comment("Exact boxes per LT block before simplification, both backends. Restart required.")
                .defineInRange("detailMaxBoxes", number(source, "detailMaxBoxes", 48, 8, 128), 8, 128);
        var transforms = common.comment("Render slopes and corner deformations. Restart required.")
                .define("detailTransforms", flag(source, "detailTransforms", true));
        common.pop().push("dh");
        var cache = common.comment("Snapshot memory per dimension in MiB. Restart required.")
                .defineInRange("detailCacheMiB", number(source, "detailCacheMiB", 256, 16, 512), 16, 512);
        var previews = common.comment("Extra preview memory per dimension in MiB, 0 disables. Restart required.")
                .defineInRange("detailPreviewMiB", number(source, "detailPreviewMiB", 32, 0, 128), 0, 128);
        var persist = common.comment("Store DH snapshots in SQLite. Restart required. Does not affect Voxy storage.")
                .define("detailPersistence", flag(source, "detailPersistence", true));
        common.pop().push("ir");
        var override = common.comment("Override IR track beds in DH or Neo Voxy.").define("overrideIrRailBlock", flag(source, "overrideIrRailBlock", false));
        var id = common.comment("Replacement block ID. Invalid IDs fall back to soul sand.")
                .define("overrideIrRailBlockId", source.getProperty("overrideIrRailBlockId", "minecraft:soul_sand"));
        var parent = common.comment("Read bed fill directly from the parent track, at extra cost.")
                .define("getIrDataFromParentDirectly", flag(source, "getIrDataFromParentDirectly", false));
        var air = common.comment("Replace air bed fill with the override block.").define("replaceIrIfAir", flag(source, "replaceIrIfAir", false));
        common.pop();
        registrar.register(ModConfig.Type.COMMON, COMMON, common.build(), () -> {
            debugLogging = logging.get();
            detailMaxBoxes = boxes.get();
            detailTransforms = transforms.get();
            detailCacheMiB = cache.get();
            detailPreviewMiB = previews.get();
            detailPersistence = persist.get();
            overrideIrRailBlock = override.get();
            overrideIrRailBlockId = id.get();
            getIrDataFromParentDirectly = parent.get();
            replaceIrIfAir = air.get();
        });

        var client = new ModConfigSpec.Builder();
        source = migrate ? old : new Properties();
        var previous = migrate ? readLegacy(dir.resolve("be_lod_voxy-client.toml")) : new Properties();
        client.push("littleTiles");
        var boost = client.comment("Allow zoom to refine LT beyond detailDistance inside the zoomed view only, on both backends.")
                .define("zoomBoost", true);
        client.pop().push("voxy");
        var distance = client.comment("LT detail radius in blocks. Beyond it bake only a material shell. 0 = native mesh LOD. Rejoin to apply.")
                .defineInRange("detailDistance", 384, 0, 32768);
        var colors = client.comment("ALL: green = exact, amber = reduced, blue = distant shell. Rejoin to apply.")
                .defineEnum("debug", legacyVoxyDebug(previous));
        client.pop().push("dh");
        var dhDistance = client.comment("LT detail cap in blocks (64x64 DH regions). 0 = use DH quality only. Cannot extend DH's own model range. Rejoin to apply.")
                .defineInRange("detailDistance", 0, 0, 32768);
        var diagnostic = client.comment("PENDING: magenta for missing data in flight. ALL: also show LT accuracy and DH tiers. Rejoin to apply.")
                .defineEnum("debug", legacyDebug(source));
        var alpha = client.comment("Use texture translucency for LT model faces. Requires DH COMPLETE transparency and restart.")
                .define("detailTextureAlpha", flag(source, "detailTextureAlpha", true));
        var sky = client.comment("Recover skylight through LT gaps. Restart required.").define("detailSkylight", flag(source, "detailSkylight", true));
        client.pop().push("ir");
        var rails = client.comment("Render graph tracks in DH or Neo Voxy.").define("distantRailModels", flag(source, "distantRailModels", true));
        var start = client.comment("Start graph rails at this percentage of vanilla view distance.")
                .defineInRange("distantRailStartPercent", number(source, "distantRailStartPercent", 50, 0, 90), 0, 90);
        var bridge = client.comment("Cover the vanilla side of the DH fade with graph rails.")
                .define("distantRailVanillaBridge", flag(source, "distantRailVanillaBridge", true));
        var iris = client.comment("Render distant IR with compatible Iris packs (DH or Neo Voxy).").define("distantIrisModels", flag(source, "distantIrisModels", true));
        var railLog = client.comment("Log rail submissions.").define("distantRailDebug", flag(source, "distantRailDebug", false));
        var stock = client.comment("Render IR rolling stock in DH or Neo Voxy.").define("distantStockModels", flag(source, "distantStockModels", true));
        var stockStart = client.comment("Start distant cars at this percentage of vanilla view distance. Lower for more overlap; 100 disables overlap.")
                .defineInRange("distantStockStartPercent", 80, 0, 100);
        var range = client.comment("Distant rolling stock radius in blocks.")
                .defineInRange("distantStockDistance", number(source, "distantStockDistance", 256, 64, 4096), 64, 4096);
        var stockLog = client.comment("Log rolling stock submissions.").define("distantStockDebug", flag(source, "distantStockDebug", false));
        client.pop();
        registrar.register(ModConfig.Type.CLIENT, CLIENT, client.build(), () -> {
            zoomBoost = boost.get();
            dhDetailDistance = dhDistance.get();
            voxyDetailDistance = distance.get();
            voxyDebug = colors.get();
            dhDebug = diagnostic.get();
            detailTextureAlpha = alpha.get();
            detailSkylight = sky.get();
            distantRailModels = rails.get();
            distantRailStartPercent = start.get();
            distantRailVanillaBridge = bridge.get();
            distantIrisModels = iris.get();
            distantRailDebug = railLog.get();
            distantStockModels = stock.get();
            distantStockStartPercent = stockStart.get();
            distantStockDistance = range.get();
            distantStockDebug = stockLog.get();
        });
    }

    private static void bind(IEventBus bus, ModContainer container, ModConfig.Type type, String file,
                             ModConfigSpec spec, Runnable apply) {
        bus.addListener((ModConfigEvent.Loading event) -> {
            if (event.getConfig().getSpec() == spec) apply.run();
        });
        bus.addListener((ModConfigEvent.Reloading event) -> {
            if (event.getConfig().getSpec() == spec) apply.run();
        });
        container.registerConfig(type, spec, file);
    }

    // Both old files used flat key=value lines. Never write to them or import over existing TOML.
    private static Properties readLegacy(Path path) {
        var properties = new Properties();
        if (Files.isRegularFile(path)) try (var reader = Files.newBufferedReader(path)) {
            properties.load(reader);
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Cannot read legacy settings {}", path, e);
        }
        return properties;
    }

    private static DebugMode legacyDebug(Properties p) {
        return flag(p, "detailDebugPendingOnly", false) ? DebugMode.PENDING
                : flag(p, "detailDebugColors", false) ? DebugMode.ALL : DebugMode.OFF;
    }

    private static VoxyDebug legacyVoxyDebug(Properties p) {
        return p.getProperty("debug", "").split("#", 2)[0].replace("\"", "").trim().equalsIgnoreCase("ALL")
                ? VoxyDebug.ALL : VoxyDebug.OFF;
    }

    private static boolean flag(Properties p, String key, boolean fallback) {
        return switch (p.getProperty(key, "").trim().toLowerCase(java.util.Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> fallback;
        };
    }

    private static int number(Properties p, String key, int fallback, int min, int max) {
        try { return Math.clamp(Integer.parseInt(p.getProperty(key, "").trim()), min, max); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    // Do not hot-switch representations while DH has cached block wrappers.
    public static final class Session {
        public static final int MAX_BOXES = Math.clamp(detailMaxBoxes, 8, 128);
        public static final int CACHE_MIB = Math.clamp(detailCacheMiB, 16, 512);
        public static final int PREVIEW_MIB = Math.clamp(detailPreviewMiB, 0, 128);
        public static final boolean PERSIST = detailPersistence;
        public static final boolean TRANSFORMS = detailTransforms;
        public static final boolean TEXTURE_ALPHA = detailTextureAlpha;
        public static final boolean SKYLIGHT = detailSkylight;
        private static volatile DebugMode debug = dhDebug;
        private static volatile int distance = dhDetailDistance;
        public static int detailDistance() { return distance; }

        public static DebugMode debug() { return debug; }

        public static void beginClientWorld() {
            distance = dhDetailDistance;
            debug = dhDebug;
            LOGGER.info("DH LT diagnostic colors: {}", debug);
        }
    }

    /**
     * Returns a validated block ID that is guaranteed to exist in the block registry.
     * If the current overrideIrRailBlockId is invalid, falls back to "minecraft:soul_sand".
     *
     * @return a valid block ID
     */
    public static String getValidatedOverrideId() {
        String id = overrideIrRailBlockId;
        if (id == null || id.isEmpty() || "minecraft:soul_sand".equals(id)) {
            return "minecraft:soul_sand";
        }
        try {
            ResourceLocation rl = ResourceLocation.parse(id);
            if (BuiltInRegistries.BLOCK.containsKey(rl)) {
                return id;
            } else {
                LOGGER.warn("Invalid override block ID '{}', using soul_sand", id);
                return "minecraft:soul_sand";
            }
        } catch (Exception e) {
            LOGGER.error("Failed to parse override block ID '{}', using soul_sand", id, e);
            return "minecraft:soul_sand";
        }
    }
}
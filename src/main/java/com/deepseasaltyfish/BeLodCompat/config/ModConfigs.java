package com.deepseasaltyfish.BeLodCompat.config;

import com.deepseasaltyfish.BeLodCompat.util.DebugLogger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

public class ModConfigs {
    private static final DebugLogger LOGGER = DebugLogger.getLogger(ModConfigs.class);
    @CfgConfig.Comment("Enable debug logging")
    public static volatile boolean debugLogging = false;

    @CfgConfig.Comment("Draw ordinary IR track graph models in DH (client, graph-enabled IR required)")
    public static volatile boolean distantRailModels = true;

    @CfgConfig.Comment("Start the DH rail layer at this percent of vanilla view distance (0-90). Lower = earlier overlap during vanilla fade.")
    public static volatile int distantRailStartPercent = 50;

    @CfgConfig.Comment("Also draw graph rails on the vanilla side of the DH fade, from distantRailStartPercent to vanilla view distance")
    public static volatile boolean distantRailVanillaBridge = true;

    @CfgConfig.Comment("Experimental: draw distant IR rails and rolling stock with compatible Iris DH shader packs")
    public static volatile boolean distantIrisModels = true;

    @CfgConfig.Comment("Opt in: DH model offsets and atlas sampling in recognized Photon / iteration / Bliss shaders (reload Iris pack)")
    public static volatile boolean irisPatchModels = false;

    @CfgConfig.Comment("Opt in: depth-aware vanilla/DH handover in supported Photon shaders (reload Iris pack)")
    public static volatile boolean irisPatchTransition = false;

    @CfgConfig.Comment("Log distant rail submissions every five seconds")
    public static volatile boolean distantRailDebug = false;

    @CfgConfig.Comment("Draw IR rolling stock in DH. Remote poses and liveries require vehicle-view IR on the server.")
    public static volatile boolean distantStockModels = true;

    @CfgConfig.Comment("Maximum DH rolling stock range in blocks (64-4096). Does not load chunks or extend entity tracking.")
    public static volatile int distantStockDistance = 256;

    @CfgConfig.Comment("Log DH rolling stock sources and model submissions every five seconds")
    public static volatile boolean distantStockDebug = false;

    @CfgConfig.Comment("Experimental DH 3.4.1 LT boxes / IR beds (restart required; use a test world)")
    public static boolean experimentalDetailModels = false;

    @CfgConfig.Comment("LT exact box budget per block before simplification (8-128, restart). Does not change DH distance tiers.")
    public static int detailMaxBoxes = 48;

    @CfgConfig.Comment("Maximum in-memory LT/IR snapshot weight per dimension in MiB (16-512, restart)")
    public static int detailCacheMiB = 256;

    @CfgConfig.Comment("Extra per-dimension LT material and IR bed previews in MiB (0-128, 0 disables, restart)")
    public static int detailPreviewMiB = 32;

    @CfgConfig.Comment("Persist detailed snapshots separately from the legacy database (restart)")
    public static boolean detailPersistence = true;

    @CfgConfig.Comment("Render supported LittleTransformableBox slopes and corner deformations (restart)")
    public static boolean detailTransforms = true;

    @CfgConfig.Comment("Use texture translucency for LT model faces (DH COMPLETE transparency, restart). LT paint alpha is independent.")
    public static boolean detailTextureAlpha = true;

    @CfgConfig.Comment("Recover missing skylight through LT gaps in DH model columns (restart)")
    public static boolean detailSkylight = true;

    @CfgConfig.Comment("Diagnostic LT colors: green=exact, amber=approximate, red=missing, magenta=pending, cyan=DH 1x1 cube, blue=DH coarse (rejoin world)")
    public static volatile boolean detailDebugColors = false;

    @CfgConfig.Comment("Highlight only pending LT model reads in magenta. Overrides detailDebugColors (rejoin world)")
    public static volatile boolean detailDebugPendingOnly = false;

    public enum DebugMode { OFF, PENDING, ALL }

    // Do not hot-switch representations while DH has cached block wrappers.
    public static final class Session {
        public static final boolean DETAILS = experimentalDetailModels;
        public static final int MAX_BOXES = Math.clamp(detailMaxBoxes, 8, 128);
        public static final int CACHE_MIB = Math.clamp(detailCacheMiB, 16, 512);
        public static final int PREVIEW_MIB = Math.clamp(detailPreviewMiB, 0, 128);
        public static final boolean PERSIST = detailPersistence;
        public static final boolean TRANSFORMS = detailTransforms;
        public static final boolean TEXTURE_ALPHA = detailTextureAlpha;
        public static final boolean SKYLIGHT = detailSkylight;
        private static volatile DebugMode debug = configuredDebug();

        private static DebugMode configuredDebug() {
            return detailDebugPendingOnly ? DebugMode.PENDING : detailDebugColors ? DebugMode.ALL : DebugMode.OFF;
        }

        public static DebugMode debug() { return debug; }

        // Never mix diagnostics from different modes in the meshes of a live connection.
        public static void beginClientWorld() {
            CfgConfig.refresh();
            debug = configuredDebug();
            LOGGER.info("DH LT diagnostic colors: {}", debug);
        }
    }

    @CfgConfig.Comment("If true, replace all Immersive Railroading rails with the block specified in 'overrideBlockId'")
    public static volatile boolean overrideIrRailBlock = false;

    @CfgConfig.Comment("Block ID to replace IR rails with (e.g., 'minecraft:stone', 'minecraft:diamond_block')." +
            "If the ID is invalid or the block does not exist, falls back to 'minecraft:soul_sand'.")
    private static volatile String overrideIrRailBlockId = "minecraft:soul_sand";

    @CfgConfig.Comment("bedFill color will be correct faster, may slow down speed.")
    public static volatile boolean getIrDataFromParentDirectly = false;

    @CfgConfig.Comment("Replace the color if IR bedFill is Air.")
    public static volatile boolean replaceIrIfAir = false;

    @CfgConfig.Comment("Enable database caching (requires restart)")
    public static boolean enableDatabase = true;

    @CfgConfig.Comment("Use asynchronous database writes (may improve performance but could lose data on crash)")
    public static volatile boolean useAsyncDbWrite = true;

    public static void register() {
        CfgConfig.register(ModConfigs.class, "belodcompat.cfg");
        if (Session.DETAILS) LOGGER.info("DH LT/IR detail: boxes={}, cache={} MiB, persist={}, transforms={}", Session.MAX_BOXES, Session.CACHE_MIB, Session.PERSIST, Session.TRANSFORMS);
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
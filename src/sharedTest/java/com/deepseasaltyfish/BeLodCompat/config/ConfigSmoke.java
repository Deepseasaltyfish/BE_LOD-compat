package com.deepseasaltyfish.BeLodCompat.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import net.neoforged.fml.config.ModConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

/** Exercise the actual NeoForge spec, including corrections and typed enum conversion. */
public final class ConfigSmoke {
    private static CommentedConfig load(Path dir, ModConfig.Type wanted) {
        var configs = new EnumMap<ModConfig.Type, CommentedConfig>(ModConfig.Type.class);
        ModConfigs.define(dir, (type, name, spec, apply) -> {
            if (configs.containsKey(type) || !name.endsWith(".toml")) throw new AssertionError(name);
            var path = dir.resolve(name);
            var parsed = new TomlParser().parse(Files.exists(path) ? read(path) : "");
            spec.correct(parsed);
            if (!spec.isCorrect(parsed)) throw new AssertionError(name);
            configs.put(type, parsed);
        });
        if (configs.size() != 2 || !configs.containsKey(wanted)) throw new AssertionError(configs.keySet());
        return configs.get(wanted);
    }

    private static String read(Path file) {
        try { return Files.readString(file); }
        catch (IOException e) { throw new AssertionError(e); }
    }

    public static void main(String[] args) throws IOException {
        var dir = Files.createTempDirectory(Path.of("."), "settings-smoke-");
        var old = dir.resolve("belodcompat.cfg");
        var voxy = dir.resolve("be_lod_voxy-client.toml");
        var client = dir.resolve("be_lod_compat-client.toml");
        var common = dir.resolve("be_lod_compat-common.toml");
        try {
            Files.writeString(old, "detailMaxBoxes=180\ndetailDebugColors=true\ndetailDebugPendingOnly=true\ndistantRailStartPercent=23\n");
            Files.writeString(voxy, "previews = true\ndebug = \"ALL\"\n");
            var first = load(dir, ModConfig.Type.CLIENT);
            if (load(dir, ModConfig.Type.COMMON).getInt("littleTiles.detailMaxBoxes") != 128
                    || first.getEnum("dh.debug", ModConfigs.DebugMode.class) != ModConfigs.DebugMode.PENDING
                    || first.getEnum("voxy.debug", ModConfigs.VoxyDebug.class) != ModConfigs.VoxyDebug.ALL
                    || !Boolean.TRUE.equals(first.get("littleTiles.zoomBoost")) || first.getInt("dh.detailDistance") != 0
                    || first.getInt("ir.distantStockStartPercent") != 80
                    || first.getInt("ir.distantRailStartPercent") != 23 || first.getInt("voxy.detailDistance") != 384) throw new AssertionError("Legacy migration");
            Files.writeString(common, "[littleTiles]\ndetailMaxBoxes = 48\n");
            Files.writeString(client, "[littleTiles]\nzoomBoost = false\n[voxy]\ndetailDistance = 256\ndebug = \"OFF\"\n[dh]\ndetailDistance = 192\ndebug = \"ALL\"\n[ir]\ndistantStockStartPercent = 72\n");
            var next = load(dir, ModConfig.Type.CLIENT);
            if (load(dir, ModConfig.Type.COMMON).getInt("littleTiles.detailMaxBoxes") != 48
                    || next.getEnum("dh.debug", ModConfigs.DebugMode.class) != ModConfigs.DebugMode.ALL
                    || next.getEnum("voxy.debug", ModConfigs.VoxyDebug.class) != ModConfigs.VoxyDebug.OFF
                    || !Boolean.FALSE.equals(next.get("littleTiles.zoomBoost")) || next.getInt("dh.detailDistance") != 192
                    || next.getInt("ir.distantStockStartPercent") != 72
                    || next.getInt("voxy.detailDistance") != 256 || next.getInt("ir.distantRailStartPercent") != 50) throw new AssertionError("TOML precedence");
            System.out.println("Configuration smoke passed: common/client TOML, legacy migration, bounds and debug modes");
        } finally {
            for (var file : java.util.List.of(old, voxy, client, common, dir)) Files.deleteIfExists(file);
        }
    }
}

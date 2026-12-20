package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.shader.ShaderPackPatches;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.logging.LogUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.file.Path;

/** Modify Iris's private in-memory copy, before include expansion and option processing. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.include.IncludeGraph", remap = false)
public abstract class MixinIrisIncludeGraph {
    @ModifyReturnValue(method = "readFile(Ljava/nio/file/Path;)Ljava/lang/String;", at = @At("RETURN"), require = 0)
    private static String belod$patch(String source, Path path) {
        boolean models = ModConfigs.irisPatchModels;
        boolean transition = ModConfigs.irisPatchTransition;
        if (!models && !transition) return source;
        try {
            String result = ShaderPackPatches.apply(path, source, models, transition);
            if (result != source) LogUtils.getLogger().info("[BE_LOD] Patched Iris shader in memory: {}", path);
            return result;
        } catch (RuntimeException e) {
            LogUtils.getLogger().warn("[BE_LOD] Keeping original Iris shader: {}", path, e);
            return source;
        }
    }
}

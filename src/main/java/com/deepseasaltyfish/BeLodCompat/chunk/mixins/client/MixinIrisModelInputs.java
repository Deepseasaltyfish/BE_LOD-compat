package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.logging.LogUtils;
import org.lwjgl.opengl.GL20C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Report the linked inputs once per DH program, independent of IR or the presence of tracks. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.compat.dh.IrisLodRenderProgram", remap = false)
public abstract class MixinIrisModelInputs {
    @WrapOperation(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL32;glGetProgrami(II)I"))
    private int belod$linked(int program, int property, Operation<Integer> original,
                             @Local(argsOnly = true, ordinal = 0) String name) {
        int value = original.call(program, property);
        if (property == GL20C.GL_LINK_STATUS && value == GL20C.GL_TRUE
                && (ModConfigs.irisPatchModels || ModConfigs.debugLogging)) {
            boolean offsets = GL20C.glGetAttribLocation(program, "irisOffsetData") >= 0;
            boolean atlas = GL20C.glGetUniformLocation(program, "dhBlockAtlas") >= 0;
            LogUtils.getLogger().info("[BE_LOD] DH shader={} offsets={} atlas={} modelInputs={}",
                    name, offsets, atlas, offsets && atlas);
        }
        return value;
    }
}

package com.deepseasaltyfish.BeLodCompat.detail;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot.*;
import com.deepseasaltyfish.BeLodCompat.util.BlockDataUtil;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBlockColorOverrideEvent.EventParam;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockFaceTexture;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderSet;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateTextureAndModelProvider;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

public final class DetailMaterials {
    private static final Cache<String, BlockState> STATES = CacheBuilder.newBuilder().maximumSize(4096).build();
    private static final Cache<BlockRenderSet, Surface> SURFACES = CacheBuilder.newBuilder().weakKeys().build();
    private static final IBlockStateTextureAndModelProvider TEXTURES =
            SingletonInjector.INSTANCE.get(IBlockStateTextureAndModelProvider.class);
    static final int MISSING = 0xff888888;
    private static final int[] ERROR_GRID = BlockFaceTexture.createErrorGridTexture().argbPixels;

    static boolean missingSprite(BlockFaceTexture texture) {
        return texture == null || (texture.width == 2 && texture.height == 2
                && java.util.Arrays.equals(texture.argbPixels, ERROR_GRID));
    }

    private static BlockState parse(String name) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), name, false).blockState();
        } catch (CommandSyntaxException invalid) {
            return Blocks.STONE.defaultBlockState();
        }
    }

    static IBlockStateWrapper wrapper(Material material, IClientLevelWrapper level) {
        BlockState state = STATES.asMap().computeIfAbsent(material.state(), DetailMaterials::parse);
        return (IBlockStateWrapper) DhApi.Delayed.wrapperFactory.getBlockStateWrapper(new Object[]{state}, level);
    }

    // Do not retain the source set in the value. DH replaces the sets on atlas reload.
    record Surface(IBlockStateWrapper wrapper, byte id, short[] tileIds, int[] base, int tintMask) {
        int color(int index, int argb) {
            return argb == -1 ? base[index] : BlockDataUtil.multiplyArgb(base[index], argb);
        }
    }

    static Surface resolve(Material material, IClientLevelWrapper level, boolean textures) {
        IBlockStateWrapper wrapper = wrapper(material, level);
        BlockRenderRegistry registry = BlockRenderRegistry.INSTANCE;
        BlockRenderSet set = textures ? registry.getRenderSet(Short.toUnsignedInt(
                registry.getOrRegisterBlockStateSetId(wrapper, level))) : null;
        Surface cached = set == null ? null : SURFACES.getIfPresent(set);
        if (cached != null && cached.wrapper == wrapper) return cached;
        short[] tiles = set == null ? new short[6] : set.faceTileIds;
        int[] colors = new int[6];
        int tintMask = 0;
        boolean canTint = level.getBlockNeedsPostTinting(wrapper);
        for (EDhDirection face : EDhDirection.ALL) {
            BlockFaceTexture texture = TEXTURES.getFaceTexture(wrapper, face);
            if (missingSprite(texture)) {
                // Some legitimate mod materials also have a missing face. Never mutate DH's shared set.
                if (set != null && tiles == set.faceTileIds) tiles = tiles.clone();
                tiles[face.faceIndex] = 0;
                if (face != EDhDirection.UP) texture = TEXTURES.getFaceTexture(wrapper, EDhDirection.UP);
            }
            colors[face.faceIndex] = baseColor(texture);
            if (canTint && TEXTURES.isFaceTinted(wrapper, face)) tintMask |= 1 << face.faceIndex;
        }
        Surface surface = new Surface(wrapper, wrapper.getMaterialId(), tiles, colors, tintMask);
        if (set != null) SURFACES.put(set, surface);
        return surface;
    }

    private static int baseColor(BlockFaceTexture texture) {
        int base = missingSprite(texture) ? 0 : BlockRenderRegistry.calculateAverageVisibleColor(texture);
        return base == 0 ? MISSING : base;
    }

    public static void representativeColor(EventParam param) {
        String serial = param.getBlockStateWrapper().getSerialString();
        boolean lt = BlockDataUtil.isLtState(serial);
        if ((!lt && !BlockDataUtil.isIrState(serial)) || !(param.getLevelWrapper() instanceof IClientLevelWrapper level)) return;
        int x = param.getBlockPosX(), y = param.getBlockPosY(), z = param.getBlockPosZ();
        DetailStore store = DetailStore.forLevel(level.getDimensionName());
        int detail = param.getDataSource() instanceof FullDataSourceV2 source ? source.getDataDetailLevel() : 0;

        // Models replace this color per cell; a column kept as a DH cube stays blue.
        if (lt && ModConfigs.Session.debug() == ModConfigs.DebugMode.ALL) {
            param.setColor(255, 45, detail == 0 ? 225 : 100, 255);
            return;
        }

        // One color covers a whole DH run. An empty top cell must not discard visible boxes below it.
        Material material = store.representative(lt, x, y, z, detail);
        int argb = MISSING;
        if (material != null) {
            IBlockStateWrapper wrapper = wrapper(material, level);
            BlockFaceTexture top = TEXTURES.getFaceTexture(wrapper, EDhDirection.UP);
            if (material.argb() == -1 && !missingSprite(top)) {
                var result = level.getBlockColorPreApi(wrapper, param.getBiomeWrapper(), x, y, z, param.getDataSource());
                if (result.success && result.payload != null) argb = result.payload.getRGB();
            } else {
                argb = BlockDataUtil.multiplyArgb(baseColor(top), material.argb());
            }
        }
        if ((argb >>> 24) == 0) argb = MISSING;
        param.setColor(argb >>> 24, argb >>> 16 & 255, argb >>> 8 & 255, argb & 255);
    }
}

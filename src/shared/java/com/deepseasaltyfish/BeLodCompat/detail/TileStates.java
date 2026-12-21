package com.deepseasaltyfish.BeLodCompat.detail;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

public final class TileStates {
    private static final Cache<String, BlockState> STATES = CacheBuilder.newBuilder().maximumSize(4096).build();

    public static BlockState resolve(String name) {
        return STATES.asMap().computeIfAbsent(name, TileStates::parse);
    }

    private static BlockState parse(String name) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), name, false).blockState();
        } catch (CommandSyntaxException invalid) {
            return Blocks.STONE.defaultBlockState();
        }
    }
}

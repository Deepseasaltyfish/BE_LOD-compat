package com.deepseasaltyfish.BeLodCompat.dh.util;

import com.deepseasaltyfish.BeLodCompat.detail.DetailSnapshot;
import com.deepseasaltyfish.BeLodCompat.dh.detail.DetailStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

public class BlockDataUtil {
    private static final String TILES = "littletiles:tiles";
    private static final String TILES_RENDERED = "littletiles:tiles_rendered";
    private static final String RAIL = "immersiverailroading:block_rail";
    private static final String RAIL_GAG = "immersiverailroading:block_rail_gag";

    // DH serializes properties after _STATE_. Underscores in the registry path are significant.
    private static boolean matchesState(String serial, String id) {
        return serial.startsWith(id) && (serial.length() == id.length() || serial.startsWith("_STATE_", id.length()));
    }

    public static boolean isLtState(String serial) {
        return matchesState(serial, TILES) || matchesState(serial, TILES_RENDERED)
                || matchesState(serial, "littletiles:tiles_ticking") || matchesState(serial, "littletiles:tiles_ticking_rendered");
    }

    public static boolean isIrState(String serial) {
        return matchesState(serial, RAIL) || matchesState(serial, RAIL_GAG);
    }

    public static String supportedEntityId(BlockEntityType<?> type) {
        ResourceLocation key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        if (key == null) return null;
        return switch (key.getNamespace()) {
            case "littletiles", "immersiverailroading" -> supportedEntityId(key.toString());
            default -> null;
        };
    }

    private static String supportedEntityId(String id) {
        // Ticking and non-ticking LT blocks share a BE type.
        return switch (id) {
            case TILES, TILES_RENDERED, RAIL, RAIL_GAG -> id;
            default -> null;
        };
    }

    public static DetailSnapshot readSavedDetail(CompoundTag tag, BlockPos pos) {
        String id = supportedEntityId(tag.getString("id"));
        if (id == null) return null;
        return isLtState(id) ? DetailSnapshot.readTiles(tag) : DetailSnapshot.Rail.read(tag, pos, RAIL.equals(id), null);
    }

    public static void readChunkTags(CompoundTag chunk, String dimName) {
        ListTag entities = chunk.getList("block_entities", Tag.TAG_COMPOUND);
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag tag = entities.getCompound(i);
            String id = supportedEntityId(tag.getString("id"));
            if (id != null) tryExtractBlockData(id, tag, BlockEntity.getPosFromTag(tag), dimName);
        }
    }

    public static void readPacketTag(BlockEntityType<?> type, CompoundTag tag, BlockPos pos, String dimName) {
        if (tag == null) return;
        String id = supportedEntityId(type);
        // The vanilla chunk packet iterator reuses a MutableBlockPos across entries.
        if (id != null) tryExtractBlockData(id, tag, pos.immutable(), dimName);
    }

    public static boolean tryExtractBlockData(String id, CompoundTag tag, BlockPos pos, String dimName) {
        if (supportedEntityId(id) == null) return false;
        return DetailStore.forLevel(dimName).capture(pos, tag, isLtState(id), RAIL.equals(id));
    }

    /**
     * Multiply two ARGB colors.
     * RGB channels are multiplied (component-wise) and normalized to 0-255.
     * Alpha uses the alpha from the overlay color (cached).
     */
    public static int multiplyArgb(int base, int overlay) {
        int baseR = (base >> 16) & 0xFF;
        int baseG = (base >> 8) & 0xFF;
        int baseB = base & 0xFF;

        int overA = (overlay >> 24) & 0xFF;
        int overR = (overlay >> 16) & 0xFF;
        int overG = (overlay >> 8) & 0xFF;
        int overB = overlay & 0xFF;

        // Multiply RGB (normalized)
        int r = (baseR * overR) / 255;
        int g = (baseG * overG) / 255;
        int b = (baseB * overB) / 255;
        // Use overlay alpha (or optionally combine)
        int a = overA;

        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}

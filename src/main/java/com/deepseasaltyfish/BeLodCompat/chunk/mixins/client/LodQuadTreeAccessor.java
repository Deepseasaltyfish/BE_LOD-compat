package com.deepseasaltyfish.BeLodCompat.chunk.mixins.client;

import com.seibel.distanthorizons.core.render.QuadTree.LodQuadTree;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.ConcurrentLinkedQueue;

/** Use DH's own upload/requeue checks without queuePosToReload's neighbour fan-out. */
@Mixin(value = LodQuadTree.class, remap = false)
public interface LodQuadTreeAccessor {
    @Accessor("sectionsToReload")
    ConcurrentLinkedQueue<Long> belod$sectionsToReload();
}

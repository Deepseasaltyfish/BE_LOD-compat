package com.deepseasaltyfish.BeLodCompat.ir.rail;

import cam72cam.immersiverailroading.ConfigGraphics;
import cam72cam.immersiverailroading.registry.DefinitionManager;
import cam72cam.immersiverailroading.track.VecYPR;
import cam72cam.immersiverailroading.track.graph.TrackSingleGeometrySegment;
import cam72cam.immersiverailroading.track.graph.WorldData;
import cam72cam.immersiverailroading.util.RailInfo;
import cam72cam.mod.MinecraftClient;
import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.opengl.RenderContext;
import cam72cam.mod.render.opengl.RenderState;
import cam72cam.mod.render.opengl.VBO;
import cam72cam.mod.world.World;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.ir.render.ShaderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import org.joml.FrustumIntersection;
import org.lwjgl.opengl.GL11;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Graph traversal and VBO cache shared by the DH and Neo Voxy adapters. */
public final class DistantRailRender {
    public interface Bridge {
        boolean prepare(double start, double end);
        void add(VBO vbo, Vec3d origin);
        void drawDistant(VBO.Binding binding);
    }

    private final WeakHashMap<TrackSingleGeometrySegment, Segment> cache = new WeakHashMap<>();
    private final Map<String, Model> models = new HashMap<>();
    private WorldData data;
    private long nextLog, nextSweep;

    public void clear() {
        cache.clear();
        for (var model : models.values()) model.vbo.free();
        models.clear();
        data = null;
        nextLog = nextSweep = 0;
    }

    public boolean hasTracks() {
        var current = WorldData.get(MinecraftClient.getPlayer().getWorld());
        if (current != data) {
            clear();
            data = current;
        }
        long now = System.nanoTime();
        if (now >= nextSweep) {
            nextSweep = now + 5_000_000_000L;
            models.values().removeIf(model -> {
                if (now - model.used < 15_000_000_000L) return false;
                model.vbo.free();
                return true;
            });
        }
        return data != null && !data.getRegions().isEmpty();
    }

    public void draw(RenderState state, Vec3d camera, boolean reverse, Bridge bridge, ShaderTarget target) {
        var projection = state.projection().copy().transpose().convertToMoj();
        var view = state.model_view().copy().transpose().convertToMoj();
        var frustum = new FrustumIntersection(projection.mul(view));
        World world = MinecraftClient.getPlayer().getWorld();
        double range = ConfigGraphics.TrackRenderDistance;
        double overlap = Math.min(range, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0);
        double start = overlap * Math.clamp(ModConfigs.distantRailStartPercent, 0, 90) / 100.0;
        boolean replay = target == null && bridge != null && bridge.prepare(start, overlap);
        int budget = 2, drawn = 0, pending = 0, failed = 0, culled = 0, near = 0;
        long now = System.nanoTime();
        for (var region : data.getRegions().values()) {
            for (var track : region.trackBlocks.values()) {
                for (var branch : track.getPaths()) {
                    for (var single : branch.values()) {
                        if (single.pointsCache == null || single.pointsCache.isEmpty()) continue;
                        var segment = cache.computeIfAbsent(single, Segment::new);
                        double distanceSq = segment.distanceSq(camera);
                        if (distanceSq > range * range || !segment.visible(frustum)) {
                            culled++;
                            continue;
                        }
                        // Never suppress a long curve merely because its parent is still in vanilla range.
                        if (segment.entirelyNear(camera, start * start)) {
                            near++;
                            continue;
                        }
                        if (segment.failed) {
                            failed++;
                            continue;
                        }
                        try {
                            if (segment.parts == null) {
                                if (budget == 0) {
                                    pending++;
                                    continue;
                                }
                                budget--;
                                segment.prepare(world, single);
                            }
                            Model model = models.get(segment.key);
                            if (model == null) {
                                var settings = segment.info.settings;
                                var trackModel = DefinitionManager.getTrack(settings.track, settings.gauge.value());
                                if (trackModel == null) {
                                    pending++;
                                    continue;
                                }
                                model = new Model(trackModel.getModel(segment.info, segment.parts));
                                models.put(segment.key, model);
                            }
                            model.used = now;
                            var local = state.clone().translate(segment.origin).stage(RenderContext.Stage.BLOCK)
                                    .depth_test(true).depth_mask(true).lightmap(0, 1);
                            if (model.draw(local, reverse, target, bridge)) {
                                drawn++;
                                if (replay && distanceSq <= overlap * overlap) bridge.add(model.vbo, segment.origin);
                            } else pending++;
                        } catch (RuntimeException ex) {
                            segment.failed = true;
                            failed++;
                            ModCore.catching(ex, "Distant rail model failed at %s", single.getAbsPos());
                        }
                    }
                }
            }
        }
        if (ModConfigs.distantRailDebug && now >= nextLog) {
            nextLog = now + 5_000_000_000L;
            ModCore.info("[IR-Distant] start=%.1f range=%.1f near=%d culled=%d pending=%d drawn=%d failed=%d models=%d",
                    start, range, near, culled, pending, drawn, failed, models.size());
        }
    }

    private static final class Model {
        final VBO vbo;
        long used;

        Model(VBO vbo) { this.vbo = vbo; }

        boolean draw(RenderState state, boolean reverse, ShaderTarget target, Bridge bridge) {
            try (VBO.Binding binding = vbo.bind(state, false)) {
                if (!binding.isLoaded() || (target != null && !target.bind())) return false;
                // UMC binds LEQUAL. The LOD target may use reversed depth.
                if (reverse) RenderSystem.depthFunc(GL11.GL_GEQUAL);
                try {
                    if (target == null && bridge != null) bridge.drawDistant(binding);
                    else binding.draw();
                } finally {
                    if (target != null) target.unbind();
                    if (reverse) RenderSystem.depthFunc(GL11.GL_LEQUAL);
                }
                return true;
            }
        }
    }

    private static final class Segment {
        final Vec3d origin;
        final double x0, y0, z0, x1, y1, z1;
        RailInfo info;
        String key;
        List<VecYPR> parts;
        boolean failed;

        Segment(TrackSingleGeometrySegment single) {
            origin = new Vec3d(single.getAbsPos()).add(single.placementPosition);
            // Cull the entire curve, not just its parent block (long spans).
            double ax = Double.POSITIVE_INFINITY, ay = ax, az = ax;
            double bx = Double.NEGATIVE_INFINITY, by = bx, bz = bx;
            for (VecYPR p : single.pointsCache) {
                ax = Math.min(ax, p.x); ay = Math.min(ay, p.y); az = Math.min(az, p.z);
                bx = Math.max(bx, p.x); by = Math.max(by, p.y); bz = Math.max(bz, p.z);
            }
            double pad = 4 * Math.max(1, single.gauge.scale());
            x0 = origin.x + ax - pad; y0 = origin.y + ay - pad; z0 = origin.z + az - pad;
            x1 = origin.x + bx + pad; y1 = origin.y + by + pad; z1 = origin.z + bz + pad;
        }

        boolean entirelyNear(Vec3d camera, double startSq) {
            double dx = Math.max(Math.abs(x0 - camera.x), Math.abs(x1 - camera.x));
            double dy = Math.max(Math.abs(y0 - camera.y), Math.abs(y1 - camera.y));
            double dz = Math.max(Math.abs(z0 - camera.z), Math.abs(z1 - camera.z));
            return dx * dx + dy * dy + dz * dz < startSq;
        }

        double distanceSq(Vec3d camera) {
            double dx = Math.max(0, Math.max(x0 - camera.x, camera.x - x1));
            double dy = Math.max(0, Math.max(y0 - camera.y, camera.y - y1));
            double dz = Math.max(0, Math.max(z0 - camera.z, camera.z - z1));
            return dx * dx + dy * dy + dz * dz;
        }

        boolean visible(FrustumIntersection frustum) {
            return frustum.testAab(
                    (float)x0, (float)y0, (float)z0, (float)x1, (float)y1, (float)z1);
        }

        void prepare(World world, TrackSingleGeometrySegment single) {
            var builder = single.getAndUpdateBuilder(world);
            info = builder.info;
            key = "distant:" + info.uniqueID;
            parts = builder.getRenderData();
        }
    }
}

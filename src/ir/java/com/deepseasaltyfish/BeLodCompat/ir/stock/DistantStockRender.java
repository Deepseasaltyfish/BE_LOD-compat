package com.deepseasaltyfish.BeLodCompat.ir.stock;

import cam72cam.immersiverailroading.entity.EntityMoveableRollingStock;
import cam72cam.immersiverailroading.registry.DefinitionManager;
import cam72cam.immersiverailroading.registry.EntityRollingStockDefinition;
import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.render.opengl.RenderContext;
import cam72cam.mod.render.opengl.RenderState;
import cam72cam.mod.world.World;
import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.ir.render.ShaderTarget;
import net.minecraft.client.Minecraft;
import org.joml.FrustumIntersection;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import static org.lwjgl.opengl.GL15.*;

public final class DistantStockRender {
    private final DistantStockSource source = new DistantStockSource();
    private final Map<EntityRollingStockDefinition, DistantStockModel> models = new WeakHashMap<>();
    private final Map<UUID, EntityMoveableRollingStock> tracked = new HashMap<>();
    private final Set<String> reported = new HashSet<>();
    private long nextLog, nextProbe, tick;
    private int range, query;
    private double vanillaRange, stockStart, fallbackStart;
    private boolean firstSubmission;

    public void clear() {
        source.clear();
        tracked.clear();
        models.clear();
        reported.clear();
        nextLog = nextProbe = 0;
        firstSubmission = false;
        if (query != 0) glDeleteQueries(query);
        query = 0;
    }

    public void beginFrame() {
        tracked.clear();
        if (query != 0 && glGetQueryObjecti(query, GL_QUERY_RESULT_AVAILABLE) != 0) {
            ModCore.info("[IR-Stock] vehicle samples passed=%d", glGetQueryObjecti(query, GL_QUERY_RESULT));
            glDeleteQueries(query);
            query = 0;
        }
    }

    public boolean prepare(Vec3d camera) {
        var mc = Minecraft.getInstance();
        var world = World.get(mc.level);
        tick = mc.level.getGameTime();
        range = Math.clamp(ModConfigs.distantStockDistance, 64, 4096);
        vanillaRange = mc.options.getEffectiveRenderDistance() * 16.0;
        // shouldRender only checks entity range, not whether its chunk is actually drawn yet.
        int percent = ModConfigs.distantStockStartPercent;
        stockStart = StockPose.lodStart(vanillaRange, percent, true);
        fallbackStart = StockPose.lodStart(vanillaRange, percent, false);
        source.update(world, camera, range, tick);
        for (var stock : world.getEntities(EntityMoveableRollingStock.class)) {
            if (!stock.isDead() && stock.getDefinitionID() != null) tracked.put(stock.getUUID(), stock);
        }
        return !tracked.isEmpty() || !source.cars.isEmpty() || ModConfigs.distantStockDebug;
    }

    public void draw(RenderState state, Vec3d camera, boolean reverse, float partial, ShaderTarget target) {
        var projection = state.projection().copy().transpose().convertToMoj();
        var view = state.model_view().copy().transpose().convertToMoj();
        var frustum = new FrustumIntersection(projection.mul(view));
        var counts = new Counts();
        long now = System.nanoTime();
        boolean debug = ModConfigs.distantStockDebug && now >= nextLog;
        boolean probe = (debug || (!firstSubmission && now >= nextProbe)) && query == 0
                && glGetQueryi(GL_SAMPLES_PASSED, GL_CURRENT_QUERY) == 0
                && (!GL.getCapabilities().OpenGL33 || glGetQueryi(GL33.GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) == 0);
        if (probe) {
            nextProbe = now + 1_000_000_000L;
            query = glGenQueries();
            glBeginQuery(GL_SAMPLES_PASSED, query);
        }
        try {
            for (var stock : tracked.values()) {
                var p = stock.internal.getPosition(partial);
                var pose = new StockPose(p.x, p.y, p.z, stock.getRotationYaw(partial),
                        stock.getRotationPitch(partial), stock.getRotationRoll(partial));
                submit(state, camera, frustum, stock.getDefinitionID(), stock.getTexture(), pose,
                        stock.internal.shouldRender(camera.x, camera.y, camera.z), reverse, counts, target);
            }
            double irTick = source.renderTick(partial);
            float fraction = source.fraction(tick, partial);
            for (var entry : source.cars.entrySet()) {
                if (tracked.containsKey(entry.getKey())) continue;
                var car = entry.getValue();
                var path = car.activePath(irTick);
                StockPose pose;
                if (path != null) {
                    pose = path.at(irTick);
                    counts.timed++;
                    if (!path.covers(irTick)) counts.held++;
                } else {
                    pose = car.pose().interpolate(car.previous(), fraction);
                }
                submit(state, camera, frustum, car.definition(), car.texture(), pose, false, reverse, counts, target);
            }
        } finally {
            if (probe) {
                glEndQuery(GL_SAMPLES_PASSED);
                if (counts.drawn == 0) {
                    glDeleteQueries(query);
                    query = 0;
                }
            }
        }
        if (debug || (probe && !firstSubmission && counts.drawn > 0)) {
            nextLog = now + 5_000_000_000L;
            ModCore.info("[IR-Stock] requests=%d tracked=%d view=%d vanillaRange=%.0f start=%.1f near=%d culled=%d drawn=%d pending=%d failed=%d first=%s distance=%.1f reverse=%s texture=%s timed=%d held=%d",
                    source.requests(), tracked.size(), source.cars.size(), vanillaRange, stockStart, counts.near, counts.culled,
                    counts.drawn, counts.pending, counts.failed, counts.definition, counts.distance, reverse, counts.texture, counts.timed, counts.held);
        }
        if (probe && counts.drawn > 0) firstSubmission = true;
    }

    private void submit(RenderState state, Vec3d camera, FrustumIntersection frustum, String definition, String texture,
                        StockPose pose, boolean vanillaEligible, boolean reverse, Counts counts, ShaderTarget target) {
        double d2 = pose.distanceSq(camera.x, camera.y, camera.z);
        if (!(d2 <= (double) range * range)) {
            counts.culled++;
            return;
        }
        double start = vanillaEligible ? stockStart : fallbackStart;
        if (d2 < start * start) {
            counts.near++;
            return;
        }
        try {
            var def = DefinitionManager.getDefinition(definition);
            if (def == null || def.getModel() == null || def.itemGroups.isEmpty()) {
                counts.pending++;
                if (reported.add(definition)) ModCore.info("[IR-Stock] Missing model or groups: %s", definition);
                return;
            }
            var model = models.computeIfAbsent(def, DistantStockModel::new);
            if (!frustum.testSphere((float)pose.x(), (float)pose.y(), (float)pose.z(), (float)model.radius)) {
                counts.culled++;
                return;
            }
            var local = state.clone().translate(pose.x(), pose.y(), pose.z())
                    .rotate(180 - pose.yaw(), 0, 1, 0).rotate(pose.pitch(), 1, 0, 0)
                    .rotate(pose.roll(), 0, 0, 1).rotate(-90, 0, 1, 0)
                    .stage(RenderContext.Stage.ENTITY).depth_mask(true).lightmap(0, 1);
            if (!model.draw(def, local, texture, reverse, target)) counts.pending++;
            else if (counts.drawn++ == 0) {
                counts.definition = definition;
                counts.texture = texture == null || texture.isEmpty() ? "default" : texture;
                counts.distance = Math.sqrt(d2);
            }
        } catch (RuntimeException | LinkageError ex) {
            counts.failed++;
            if (reported.add(definition)) ModCore.info("[IR-Stock] Model failed for %s: %s", definition, ex.toString());
        }
    }

    private static final class Counts {
        int near, culled, drawn, pending, failed, timed, held;
        String definition, texture;
        double distance;
    }
}

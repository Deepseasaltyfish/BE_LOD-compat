package com.deepseasaltyfish.BeLodCompat.ir.stock;

import cam72cam.immersiverailroading.entity.physics.chrono.ChronoState;
import cam72cam.immersiverailroading.net.offline.VehicleRequestPacket;
import cam72cam.immersiverailroading.track.VecYPR;
import cam72cam.immersiverailroading.track.graph.VehicleData;
import cam72cam.immersiverailroading.track.graph.WorldData;
import cam72cam.mod.ModCore;
import cam72cam.mod.math.Vec3d;
import cam72cam.mod.world.World;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Client-only reader of IR's world-view snapshot. Never touches the global railway map's selection. */
final class DistantStockSource {
    private static final int INTERVAL = 5; // IR publishes the actual pose once per physics cycle.
    record Car(String definition, String texture, StockPose pose, StockPose previous,
               StockPose.Path path, StockPose.Path priorPath) {
        StockPose.Path activePath(double tick) {
            if (path == null || !Double.isFinite(tick)) return null;
            // A fresh forecast can arrive before the client has finished the preceding tick.
            if (tick < path.firstTick() && priorPath != null && priorPath.covers(tick)) return priorPath;
            return path;
        }
    }

    private static StockPose pose(VecYPR p) {
        return new StockPose(p.x, p.y, p.z, p.getYaw(), p.getPitch(), p.getRoll());
    }

    private ChronoState clock;
    private VehicleData data;
    private List<VehicleData.MapVehicle> last;
    private long nextRequest, received;
    private int requests;
    Map<UUID, Car> cars = Map.of();

    void clear() {
        data = null;
        clock = null;
        last = null;
        cars = Map.of();
        requests = 0;
        nextRequest = received = 0;
    }

    void update(World world, Vec3d camera, int range, long tick) {
        var graph = WorldData.get(world);
        var vehicles = graph == null ? null : graph.getVehicles();
        if (vehicles != data) {
            clear();
            data = vehicles;
            if (data != null) last = data.getViewVehicles(); // ignore an old snapshot on re-enable
        }
        if (data == null) return;
        clock = ChronoState.getState(world);
        if (tick >= nextRequest) {
            nextRequest = tick + INTERVAL;
            new VehicleRequestPacket(world, (int) Math.floor(camera.x - range), (int) Math.floor(camera.z - range),
                    (int) Math.ceil(camera.x + range), (int) Math.ceil(camera.z + range), true).sendToServer();
            requests++;
            if (requests == 5) ModCore.info("[IR-Stock] IR view after four requests: %d vehicles, range=%d", cars.size(), range);
        }
        var snapshot = data.getViewVehicles();
        if (snapshot != last) {
            var updated = new HashMap<UUID, Car>();
            for (var vehicle : snapshot) {
                var old = cars.get(vehicle.id());
                if (old != null && !old.definition.equals(vehicle.defID())) old = null;
                var motion = vehicle.motion();
                StockPose.Path path = null;
                if (!motion.poses().isEmpty()) {
                    var samples = new StockPose[motion.poses().size()];
                    for (int i = 0; i < samples.length; i++) samples[i] = pose(motion.poses().get(i));
                    path = new StockPose.Path(motion.firstTick(), samples);
                }
                // Only use arrival-based interpolation for untimed snapshots. Don't replay a stale pose on stop.
                var previous = old != null && old.path == null ? old.pose : null;
                updated.put(vehicle.id(), new Car(vehicle.defID(), vehicle.texture(), pose(vehicle.pos()),
                        previous, path, old == null ? null : old.path));
            }
            cars = updated;
            last = snapshot;
            received = tick;
        } else if (tick - received > 60) {
            cars = Map.of(); // no ghost trains after a lost stream
        }
    }

    double renderTick(float partial) {
        return clock == null ? Double.NaN : StockPose.renderTick(clock.getTickID(), clock.getTickSkew(), partial);
    }

    float fraction(long tick, float partial) {
        return Math.clamp((tick - received + partial) / INTERVAL, 0f, 1f);
    }

    int requests() { return requests; }
}

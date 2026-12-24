package com.deepseasaltyfish.BeLodCompat.ir.stock;

/** Vehicle root transform only. IR supplies world coordinates and angles in degrees. */
record StockPose(double x, double y, double z, float yaw, float pitch, float roll) {
    double distanceSq(double cx, double cy, double cz) {
        double dx = x - cx, dy = y - cy, dz = z - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    // Use the car origin, not the bounding sphere: a long coach must not switch to LOD sooner.
    // Keep a short guard for snapshots during entity spawn/despawn, but still fill gaps when
    // the server's tracking range or the client's entity distance is shorter than terrain range.
    static double lodStart(double vanillaRange, int startPercent, boolean vanillaEligible) {
        double start = vanillaRange * startPercent / 100.0;
        return vanillaEligible ? start : Math.min(start, Math.min(64, vanillaRange * 0.5));
    }

    StockPose interpolate(StockPose previous, float partial) {
        if (previous == null || partial >= 1 || distanceSq(previous.x, previous.y, previous.z) > 64 * 64) return this;
        if (partial <= 0) return previous;
        return new StockPose(previous.x + (x - previous.x) * partial,
                previous.y + (y - previous.y) * partial, previous.z + (z - previous.z) * partial,
                angle(previous.yaw, yaw, partial), angle(previous.pitch, pitch, partial), angle(previous.roll, roll, partial));
    }

    /** IR advances its clock at tick start. Vanilla draws between the previous and current tick. */
    static double renderTick(double currentTick, double skew, float partial) {
        return currentTick - (1.0 - partial) * skew;
    }

    record Path(int firstTick, StockPose[] poses) {
        boolean covers(double tick) {
            return tick >= firstTick && tick <= firstTick + poses.length - 1;
        }

        StockPose at(double tick) {
            double index = tick - firstTick;
            if (index <= 0) return poses[0];
            if (index >= poses.length - 1) return poses[poses.length - 1];
            int i = (int) index;
            return poses[i + 1].interpolate(poses[i], (float) (index - i));
        }
    }

    private static float angle(float from, float to, float partial) {
        float delta = (to - from) % 360;
        if (delta > 180) delta -= 360;
        if (delta < -180) delta += 360;
        return from + delta * partial;
    }
}

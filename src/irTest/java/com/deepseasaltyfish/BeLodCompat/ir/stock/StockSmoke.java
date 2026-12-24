package com.deepseasaltyfish.BeLodCompat.ir.stock;

/** Pure math checks: do not start Minecraft, open a world or require a GL context. */
public final class StockSmoke {
    public static void main(String[] args) {
        double start = StockPose.lodStart(208, 80, true);
        check(start == 166.4 && 73.3 < start && 180 > start, "tracked car overlap before fog");
        check(StockPose.lodStart(208, 100, true) == 208, "no overlap");
        check(StockPose.lodStart(208, 80, false) == 64, "snapshot during tracking handoff");
        check(StockPose.lodStart(64, 80, false) == 32, "low view distance fallback");
        check(StockPose.lodStart(208, 20, false) <= StockPose.lodStart(208, 20, true),
                "losing the tracked entity must not delay the snapshot");
        var before = new StockPose(1, 8, -2, 179, -10, -5);
        var after = new StockPose(5, 10, 0, -179, 10, 3);
        var mid = after.interpolate(before, 0.5f);
        check(mid.x() == 3 && mid.y() == 9 && mid.z() == -1, "translation");
        check(mid.yaw() == 180 && mid.pitch() == 0 && mid.roll() == -1, "body");
        check(after.interpolate(null, 0.2f) == after && after.interpolate(before, 1) == after, "new vehicle/end");
        check(after.interpolate(before, 0) == before, "start");
        var teleport = new StockPose(200, 0, 0, 0, 0, 0);
        check(teleport.interpolate(after, 0.1f) == teleport, "never interpolate a teleport");
        var forecast = new StockPose.Path(100, new StockPose[]{before, after});
        check(forecast.at(StockPose.renderTick(101, 1, 0.5f)).equals(mid), "IR clock rather than arrival time");
        check(forecast.at(StockPose.renderTick(101, 0.5, 0)).equals(mid), "reduced TPS");
        check(!forecast.covers(99) && forecast.at(99) == before, "future forecast");
        check(!forecast.covers(102) && forecast.at(102) == after, "hold last sample, no runaway");
        // Five possible relative phases of the 5-tick request and IR physics cycles.
        var samples = new StockPose[10];
        for (int i = 0; i < samples.length; i++) samples[i] = new StockPose(i, 0, 0, 0, 0, 0);
        var trajectory = new StockPose.Path(100, samples);
        for (int phase = 0; phase < 5; phase++) {
            for (int frame = 0; frame < 20; frame++) {
                double t = 100 + phase + frame * 0.25;
                check(trajectory.at(t).x() == t - 100, "phase-independent playback");
            }
        }
        System.out.println("Stock smoke passed: near/far handoff, pose, wrap, teleport, IR clock, reduced TPS, phase and late packets");
    }

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }
}

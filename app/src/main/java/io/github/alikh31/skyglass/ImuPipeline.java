package io.github.alikh31.skyglass;

/** Bias learning + fusion + rate/status reporting shared by every glasses IMU source. */
final class ImuPipeline {
    private final Mahony fusion = new Mahony();
    private final HeadSmoother smoother = new HeadSmoother();
    private final SampleClock clock = new SampleClock();
    private final MagCompass compass = Settings.magBiasValid ? new MagCompass(Settings.magBias.clone()) : new MagCompass();
    private int magCount;

    /** Magnetometer sample from the glasses, body frame. */
    void mag(float x, float y, float z, long timestampNs) {
        if (++magCount % 4 != 0) return;
        compass.add(fusion.q, x, y, z, timestampNs);
        PoseHub hub = PoseHub.I;
        boolean ok = compass.calibrated();
        hub.setCompass(ok, compass.northHeadingDeg);
        if (magCount % 400 != 0) return;
        if (ok && compass.coverageDeg() >= 50) {
            System.arraycopy(compass.bias, 0, Settings.magBias, 0, 3);
            Settings.magBiasValid = true;
        }
        hub.compassInfo = ok
                ? String.format(java.util.Locale.ROOT, "locked: field %.0f (expected %.0f), dip %.0f° (expected %.0f°), steady to %.1f°",
                        compass.fieldStrength, Settings.expectedFieldUt, compass.dipDeg, Settings.expectedDipDeg, Math.max(0, compass.residualDeg))
                : String.format(java.util.Locale.ROOT, "learning: look around (%d° of 50° covered%s)", compass.coverageDeg(),
                        compass.residualDeg > 15 ? String.format(java.util.Locale.ROOT, ", unsteady %.0f°", compass.residualDeg) : "");
    }
    private final XrealImu.BiasTracker bias = new XrealImu.BiasTracker();
    private long lastTs, windowStart = System.nanoTime();
    private int count;
    private long lastArrival;
    /** Arrival-gap stats: how bursty the TCP delivery is (samples are produced every 1 ms). */
    private int gapsOver3ms, gapN;
    private float gapMax;

    void add(XrealProtocol.Sample s) {
        PoseHub hub = PoseHub.I;
        float dt = lastTs == 0 ? 0 : (s.timestampNs - lastTs) / 1e9f;
        lastTs = s.timestampNs;
        bias.add(s, dt);
        float wx = s.gx - bias.x, wy = s.gy - bias.y, wz = s.gz - bias.z;
        fusion.update(wx, wy, wz, s.ax, s.ay, s.az, dt);
        long at = clock.toLocal(s.timestampNs, System.nanoTime());
        if (smoother.update(fusion.q, wx, wy, wz, dt, Settings.smooth))
            hub.setGlasses(smoother.q, smoother.rate[0], smoother.rate[1], smoother.rate[2], at);
        else
            hub.setGlasses(fusion.q, wx, wy, wz, at);
        count++;
        long now = System.nanoTime();
        if (lastArrival != 0) {
            float gap = (now - lastArrival) / 1e6f;
            gapN++;
            if (gap > 3) gapsOver3ms++;
            gapMax = Math.max(gapMax, gap);
        }
        lastArrival = now;
        if (now - windowStart > 1_000_000_000L) {
            hub.glassesRateHz = count * 1e9f / (now - windowStart);
            hub.arrivalInfo = String.format(java.util.Locale.ROOT, "arrival gaps >3ms %.1f%%, max %.1f ms",
                    gapN == 0 ? 0 : 100f * gapsOver3ms / gapN, gapMax);
            gapsOver3ms = 0; gapN = 0; gapMax = 0;
            hub.glassesStatus = bias.calibrated ? "streaming" : "streaming (hold still to calibrate gyro)";
            count = 0;
            windowStart = now;
        }
    }
}

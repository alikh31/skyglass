package io.github.alikh31.skyglass;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Real One capture: which magnetometer axis assignment keeps the field fixed in the world, and how steady is the compass. */
public class MagTest {
    static double[] run(String file, List<long[]> marks, List<String> names, boolean report) throws Exception {
        XrealOneProtocol.Reader r = new XrealOneProtocol.Reader(new BufferedInputStream(new FileInputStream(file)));
        XrealProtocol.Sample x = new XrealProtocol.Sample();
        Mahony m = new Mahony(); XrealImu.BiasTracker bias = new XrealImu.BiasTracker();
        MagCompass mc = new MagCompass();
        List<double[]> log = new ArrayList<>();
        long[] t0 = {-1}; long[] now = {0};
        r.mag = (mx, my, mz, ts) -> {
            if (now[0] < 2_000_000_000L) return;
            mc.add(m.q, mx, my, mz, ts);
            float[] rr = new float[9]; Astro.quatToRows(m.q, rr);
            log.add(new double[] {now[0], mx, my, mz, rr[0], rr[1], rr[2], rr[3], rr[4], rr[5], Astro.forwardHeadingDeg(m.q)});
        };
        long last = 0;
        while (r.next(x)) {
            if (t0[0] < 0) t0[0] = x.timestampNs;
            now[0] = x.timestampNs - t0[0];
            float dt = last == 0 ? 0 : (x.timestampNs - last) / 1e9f; last = x.timestampNs;
            bias.add(x, dt);
            m.update(x.gx - bias.x, x.gy - bias.y, x.gz - bias.z, x.ax, x.ay, x.az, dt);
        }
        // Compass heading of a fixed world direction = constant if everything is right: spread of north heading over the run.
        double sx = 0, sy = 0, sxR = 0, syR = 0; int n = 0; double minYaw = 1e9, maxYaw = -1e9;
        List<double[]> hs = new ArrayList<>();
        for (double[] e : log) {
            if (e[0] > 66e9) break;   // before buttons / taking the glasses off
            double bx = e[1] - mc.bias[0], by = e[2] - mc.bias[1], bz = e[3] - mc.bias[2];
            double vx = e[4] * bx + e[5] * by + e[6] * bz, vy = e[7] * bx + e[8] * by + e[9] * bz;
            double ux = e[4] * e[1] + e[5] * e[2] + e[6] * e[3], uy = e[7] * e[1] + e[8] * e[2] + e[9] * e[3];
            hs.add(new double[] {Math.atan2(vx, vy), Math.atan2(ux, uy)});
            sx += Math.sin(hs.get(n)[0]); sy += Math.cos(hs.get(n)[0]); sxR += Math.sin(hs.get(n)[1]); syR += Math.cos(hs.get(n)[1]); n++;
        }
        double mean = Math.atan2(sx, sy), meanR = Math.atan2(sxR, syR), var = 0, varR = 0;
        for (double[] h : hs) {
            double d = Math.atan2(Math.sin(h[0] - mean), Math.cos(h[0] - mean)), dr = Math.atan2(Math.sin(h[1] - meanR), Math.cos(h[1] - meanR));
            var += d * d; varR += dr * dr;
        }
        double sd = Math.toDegrees(Math.sqrt(var / n)), sdR = Math.toDegrees(Math.sqrt(varR / n));
        if (report) System.out.printf("offset (%.1f, %.1f, %.1f)  field %.1f  dip %.1f° down  coverage %d°  calibrated %s  residual %.1f°%n",
                mc.bias[0], mc.bias[1], mc.bias[2], mc.fieldStrength, mc.dipDeg, mc.coverageDeg(), mc.calibrated(), mc.residualDeg);
        return new double[] {sd, sdR, mc.fieldStrength, mc.dipDeg};
    }

    public static void main(String[] a) throws Exception {
        int best = -1; double bestSd = 1e9, second = 1e9;
        for (int i = 0; i < XrealOneProtocol.MAG_AXES.length; i++) {
            XrealOneProtocol.magAxes = i;
            double[] res = run(a[0], null, null, false);
            if (res[0] < bestSd) { second = bestSd; bestSd = res[0]; best = i; } else if (res[0] < second) second = res[0];
        }
        int[] ax = XrealOneProtocol.MAG_AXES[best];
        System.out.printf("best axis assignment #%d: imu x = %smag %c, imu y = %smag %c, imu z = %smag %c  (compass spread %.1f°, next best %.1f°)%n",
                best, ax[1] < 0 ? "-" : "", "xyz".charAt(ax[0]), ax[3] < 0 ? "-" : "", "xyz".charAt(ax[2]), ax[5] < 0 ? "-" : "", "xyz".charAt(ax[4]), bestSd, second);
        XrealOneProtocol.magAxes = best;
        double[] res = run(a[0], null, null, true);
        System.out.printf("north heading spread while the head turns ±50°: %.1f° with the learned offset, %.1f° without%n", res[0], res[1]);
        boolean ok = res[0] < 6 && second > res[0] * 2 && res[1] > res[0] * 3;
        System.out.println(ok ? "PASS" : "FAIL");
        System.out.println("BEST_INDEX " + best);
        System.exit(ok ? 0 : 1);
    }
}

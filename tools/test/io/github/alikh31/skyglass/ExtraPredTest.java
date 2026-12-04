package io.github.alikh31.skyglass;

import java.io.*;
import java.util.*;

/**
 * Real One capture, 120 Hz frames, true latency = 24 ms (phone) + X ms (glasses). Base 24 ms is predicted
 * with the raw gyro rate; the extra X with a low-passed rate (time constant tau). Jitter = RMS frame-to-frame
 * change of the display error while turning; error = mean display error.
 */
public class ExtraPredTest {
    static final double PX = 1920 / 47.4;

    public static void main(String[] a) throws Exception {
        List<float[]> q = new ArrayList<>(), w = new ArrayList<>();
        XrealOneProtocol.Reader r = new XrealOneProtocol.Reader(new BufferedInputStream(new FileInputStream(a[0])));
        XrealProtocol.Sample x = new XrealProtocol.Sample();
        Mahony m = new Mahony(); XrealImu.BiasTracker bias = new XrealImu.BiasTracker();
        long last = 0;
        while (r.next(x)) {
            float dt = last == 0 ? 0 : (x.timestampNs - last) / 1e9f; last = x.timestampNs;
            bias.add(x, dt);
            float gx = x.gx - bias.x, gy = x.gy - bias.y, gz = x.gz - bias.z;
            m.update(gx, gy, gz, x.ax, x.ay, x.az, dt);
            q.add(m.q.clone()); w.add(new float[] {gx, gy, gz});
        }
        int fails = 0;
        for (int X : new int[] {10, 20, 30}) {
            System.out.printf("glasses add %d ms%n  %-34s jitter px/frame   error px%n", X, "");
            double[] none = run(q, w, 24 + X, 24, 0, 0), raw = run(q, w, 24 + X, 24, X, 0);
            System.out.printf("  %-34s %8.2f %14.1f%n", "Pred 0 (lag stays)", none[0], none[1]);
            System.out.printf("  %-34s %8.2f %14.1f%n", "Pred " + X + ", raw rate (before)", raw[0], raw[1]);
            for (int tau : new int[] {15, 30, 60}) {
                double[] s = run(q, w, 24 + X, 24, X, tau);
                System.out.printf("  %-34s %8.2f %14.1f%n", "Pred " + X + ", smoothed rate " + tau + " ms", s[0], s[1]);
                if (tau == 30 && !(s[1] < none[1] * 0.75 && s[0] < none[0] * 1.1)) fails++;
            }
        }
        System.out.println(fails == 0 ? "PASS smoothed extra prediction: lag down 25%+, jitter within 10% of Pred 0" : "FAIL");
        System.exit(fails);
    }

    static double[] run(List<float[]> q, List<float[]> w, int L, int base, int extra, int tauMs) {
        float[] slow = new float[3], p = new float[4], p2 = new float[4], inv = new float[4], d = new float[4];
        double[] prevE = null; double jit = 0, err = 0, frameT = 3000; int n = 0, next = 3000;
        for (int i = 0; i < q.size() - 80; i++) {
            float[] wi = w.get(i);
            float alpha = tauMs == 0 ? 1f : 1f / (tauMs + 1f);
            for (int c = 0; c < 3; c++) slow[c] += alpha * (wi[c] - slow[c]);
            if (i < next) continue;
            frameT += 1000.0 / 120; next = (int) Math.round(frameT);
            Astro.predict(q.get(i), wi[0], wi[1], wi[2], base / 1000f, p);
            Astro.predict(p, slow[0], slow[1], slow[2], extra / 1000f, p2);
            float[] truth = q.get(i + L);
            inv[0] = p2[0]; inv[1] = -p2[1]; inv[2] = -p2[2]; inv[3] = -p2[3];
            Astro.quatMul(inv, truth, d);
            double s = d[0] < 0 ? -2 : 2;
            double[] e = {Math.toDegrees(d[1] * s), Math.toDegrees(d[2] * s)};
            double speed = Math.sqrt(wi[0] * wi[0] + wi[1] * wi[1] + wi[2] * wi[2]);
            if (prevE != null && speed > 0.2 && speed < 1.5) {
                jit += Math.pow(e[0] - prevE[0], 2) + Math.pow(e[1] - prevE[1], 2);
                err += Math.hypot(e[0], e[1]); n++;
            }
            prevE = e;
        }
        return new double[] {Math.sqrt(jit / n) * PX, err / n * PX};
    }
}

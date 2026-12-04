package io.github.alikh31.skyglass;

import java.io.*;
import java.util.*;

/**
 * Display-pipeline simulation on the real One capture. Truth = fused 1 kHz orientation. Each 120 Hz frame samples
 * the newest pose, predicts H ms ahead and is seen L ms later. Error = shown vs true orientation at the moment of
 * display. Jitter = RMS frame-to-frame change of that error while the head moves (what the eye sees as shaking).
 */
public class JitterSimTest {
    static final double PX_PER_DEG = 1920 / 47.4;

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
        System.out.println("scenario                                             jitter px/frame   error px (mean)");
        double old45 = run(q, w, "before: delay 31/39/47 ms varying, predict 45", new int[] {32, 39, 47}, new double[] {.57, .17, .26}, 45, 0, 0.13);
        run(q, w, "before: delay varying, predict 5 (current setting)", new int[] {32, 39, 47}, new double[] {.57, .17, .26}, 5, 0, 0.13);
        run(q, w, "paced: fixed 33 ms, no prediction", new int[] {33}, new double[] {1}, 0, 0, 0);
        double best = Double.MAX_VALUE; int bestTau = 0;
        for (int tau : new int[] {0, 4, 8, 12, 20, 30}) {
            double j = run(q, w, "paced: fixed 33 ms, predict 33, rate filter " + tau + " ms", new int[] {33}, new double[] {1}, 33, tau, 0);
            if (j < best) { best = j; bestTau = tau; }
        }
        System.out.printf("best rate filter: %d ms; jitter %.2f -> %.2f px/frame (%.0f%% less)%n", bestTau, old45, best, 100 * (1 - best / old45));
        System.exit(best < old45 * 0.5 ? 0 : 1);
    }

    static double run(List<float[]> q, List<float[]> w, String name, int[] lat, double[] prob, int h, int tauMs, double dupProb) {
        Random rnd = new Random(7);
        float[] rate = new float[3], p = new float[4], inv = new float[4], d = new float[4];
        double[] prevE = null; float[] prevShown = null;
        double jit = 0, err = 0; int n = 0, nextFrame = 3000; double frameT = 3000;
        for (int i = 0; i < q.size() - 60; i++) {
            float[] wi = w.get(i);
            float alpha = tauMs == 0 ? 1f : 1f / (tauMs + 1f);
            for (int c = 0; c < 3; c++) rate[c] += alpha * (wi[c] - rate[c]);
            if (i < nextFrame) continue;
            frameT += 1000.0 / 120; nextFrame = (int) Math.round(frameT);
            double u = rnd.nextDouble(), acc = 0; int L = lat[lat.length - 1];
            for (int k = 0; k < lat.length; k++) { acc += prob[k]; if (u < acc) { L = lat[k]; break; } }
            float[] shown;
            if (prevShown != null && rnd.nextDouble() < dupProb) shown = prevShown;
            else { Astro.predict(q.get(i), rate[0], rate[1], rate[2], h / 1000f, p); shown = p.clone(); }
            prevShown = shown;
            float[] truth = q.get(i + L);
            inv[0] = shown[0]; inv[1] = -shown[1]; inv[2] = -shown[2]; inv[3] = -shown[3];
            Astro.quatMul(inv, truth, d);
            double s = d[0] < 0 ? -2 : 2;
            double[] e = {Math.toDegrees(d[1] * s), Math.toDegrees(d[2] * s), Math.toDegrees(d[3] * s)};
            double speed = Math.sqrt(wi[0] * wi[0] + wi[1] * wi[1] + wi[2] * wi[2]);
            if (prevE != null && speed > 0.2 && speed < 1.5) {
                double dj = Math.sqrt(Math.pow(e[0] - prevE[0], 2) + Math.pow(e[1] - prevE[1], 2));
                jit += dj * dj; err += Math.sqrt(e[0] * e[0] + e[1] * e[1]); n++;
            }
            prevE = e;
        }
        double j = Math.sqrt(jit / n) * PX_PER_DEG, me = err / n * PX_PER_DEG;
        System.out.printf("%-52s %10.2f %16.1f%n", name, j, me);
        return j;
    }
}

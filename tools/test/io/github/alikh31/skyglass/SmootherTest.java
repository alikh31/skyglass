package io.github.alikh31.skyglass;

import java.io.*;
import java.util.*;

/**
 * Real One capture. Jitter: while the head is still, RMS deviation (deg) of the displayed pose from its own
 * 0.25 s centred average. Motion error: while moving, angle (deg) between the displayed pose predicted 30 ms
 * ahead and the true pose 30 ms later.
 */
public class SmootherTest {
    static double midDev(float[][] o, int i, int h) {
        float[] a = o[i - h], b = o[i + h], m = new float[4];
        float sg = a[0]*b[0]+a[1]*b[1]+a[2]*b[2]+a[3]*b[3] < 0 ? -1 : 1;
        for (int c = 0; c < 4; c++) m[c] = a[c] + sg * b[c];
        double n = Math.sqrt(m[0]*m[0]+m[1]*m[1]+m[2]*m[2]+m[3]*m[3]); for (int c = 0; c < 4; c++) m[c] /= n;
        return Astro.angleDeg(o[i], m);
    }

    public static void main(String[] a) throws Exception {
        if (a.length > 1) { String[] v = a[1].split(";"); for (int k = 0; k < v.length; k++) { String[] f = v[k].split(","); HeadSmoother.PRESETS[k + 1] = new float[] {Float.parseFloat(f[0]), Float.parseFloat(f[1]), Float.parseFloat(f[2])}; } }
        List<float[]> fq = new ArrayList<>(), fw = new ArrayList<>(); List<Float> dts = new ArrayList<>();
        XrealOneProtocol.Reader r = new XrealOneProtocol.Reader(new BufferedInputStream(new FileInputStream(a[0])));
        XrealProtocol.Sample x = new XrealProtocol.Sample();
        Mahony m = new Mahony(); XrealImu.BiasTracker bias = new XrealImu.BiasTracker();
        long last = 0;
        while (r.next(x)) {
            float dt = last == 0 ? 0 : (x.timestampNs - last) / 1e9f; last = x.timestampNs;
            bias.add(x, dt);
            float gx = x.gx - bias.x, gy = x.gy - bias.y, gz = x.gz - bias.z;
            m.update(gx, gy, gz, x.ax, x.ay, x.az, dt);
            fq.add(m.q.clone()); fw.add(new float[] {gx, gy, gz}); dts.add(dt);
        }
        int n = fq.size(), L = 30, W = 125;
        double[] baseJit = null, baseErr = null;
        int fails = 0;
        System.out.println("preset   jitter(deg)  jitter-with-pred   motion-err(deg,pred 30ms)   p95");
        for (int pi = 0; pi < HeadSmoother.NAMES.length; pi++) {
            HeadSmoother s = new HeadSmoother();
            float[][] out = new float[n][], outPred = new float[n][];
            for (int i = 0; i < n; i++) {
                float[] w = fw.get(i);
                float[] q = fq.get(i), rate = w;
                if (s.update(q, w[0], w[1], w[2], dts.get(i), pi)) { q = s.q.clone(); rate = s.rate.clone(); }
                out[i] = q;
                float[] p = new float[4];
                Astro.predict(q, rate[0], rate[1], rate[2], L / 1000f, p);
                outPred[i] = p;
            }
            double js = 0, jp = 0; int jn = 0;
            List<Double> err = new ArrayList<>();
            for (int i = 3000 + W; i + Math.max(L, W) < n; i++) {
                float[] w = fw.get(i);
                double speed = Math.sqrt(w[0]*w[0] + w[1]*w[1] + w[2]*w[2]);
                if (speed < 0.3) {
                    double d = midDev(out, i, 8), dp = midDev(outPred, i, 8);
                    js += d * d; jp += dp * dp; jn++;
                } else if (speed > 0.3) err.add(Astro.angleDeg(outPred[i], fq.get(i + L)));
            }
            Collections.sort(err);
            double jit = Math.sqrt(js / jn), jitP = Math.sqrt(jp / jn), me = err.stream().mapToDouble(d -> d).average().orElse(0), p95 = err.get(err.size() * 95 / 100);
            System.out.printf("%-8s %10.4f %18.4f %18.2f %18.2f%n", HeadSmoother.NAMES[pi], jit, jitP, me, p95);
            if (pi == 0) { baseJit = new double[] {jitP}; baseErr = new double[] {me}; }
            else {
                if (!(jitP < baseJit[0])) { System.out.println("FAIL " + HeadSmoother.NAMES[pi] + " does not reduce predicted jitter"); fails++; }
                if (!(me < baseErr[0] + 0.3)) { System.out.println("FAIL " + HeadSmoother.NAMES[pi] + " adds too much motion error"); fails++; }
            }
        }
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails);
    }
}

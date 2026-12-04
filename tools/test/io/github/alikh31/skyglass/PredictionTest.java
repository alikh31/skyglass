package io.github.alikh31.skyglass;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** On the real One capture: how far off is the shown pose L ms later, with and without gyro prediction? */
public class PredictionTest {
    public static void main(String[] a) throws Exception {
        XrealOneProtocol.Reader r = new XrealOneProtocol.Reader(new BufferedInputStream(new FileInputStream(a[0])));
        XrealProtocol.Sample x = new XrealProtocol.Sample();
        Mahony m = new Mahony(); XrealImu.BiasTracker bias = new XrealImu.BiasTracker();
        List<float[]> qs = new ArrayList<>(), ws = new ArrayList<>();
        long last = 0;
        while (r.next(x)) {
            float dt = last == 0 ? 0 : (x.timestampNs - last) / 1e9f; last = x.timestampNs;
            bias.add(x, dt);
            float gx = x.gx - bias.x, gy = x.gy - bias.y, gz = x.gz - bias.z;
            m.update(gx, gy, gz, x.ax, x.ay, x.az, dt);
            qs.add(m.q.clone()); ws.add(new float[] {gx, gy, gz});
        }
        int fails = 0;
        System.out.println("latency  mean err no-pred  mean err pred   p95 no-pred  p95 pred   (deg, moving samples only)");
        for (int lat : new int[] {15, 30, 50}) {
            List<Double> e0 = new ArrayList<>(), e1 = new ArrayList<>();
            float[] p = new float[4];
            for (int i = 3000; i + lat < qs.size(); i++) {
                float[] w = ws.get(i);
                if (Math.sqrt(w[0]*w[0] + w[1]*w[1] + w[2]*w[2]) < 0.3) continue;   // only while the head moves
                Astro.predict(qs.get(i), w[0], w[1], w[2], lat / 1000f, p);
                e0.add(Astro.angleDeg(qs.get(i), qs.get(i + lat)));
                e1.add(Astro.angleDeg(p, qs.get(i + lat)));
            }
            double m0 = e0.stream().mapToDouble(d -> d).average().orElse(0), m1 = e1.stream().mapToDouble(d -> d).average().orElse(0);
            Collections.sort(e0); Collections.sort(e1);
            System.out.printf("%3d ms   %8.2f          %8.2f        %8.2f     %8.2f%n", lat, m0, m1, e0.get(e0.size() * 95 / 100), e1.get(e1.size() * 95 / 100));
            if (!(m1 < m0 * 0.5)) fails++;
        }
        System.out.println(fails == 0 ? "PASS prediction at least halves the error" : "FAIL");
        System.exit(fails);
    }
}

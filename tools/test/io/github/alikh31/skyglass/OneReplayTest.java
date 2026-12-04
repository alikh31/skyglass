package io.github.alikh31.skyglass;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** Replays a real XREAL One sensor capture (TCP 52998) through the reader and fusion, checks each labelled motion. */
public class OneReplayTest {
    public static void main(String[] a) throws Exception {
        byte[] raw = Files.readAllBytes(Paths.get(a[0]));
        List<long[]> marks = new ArrayList<>(); List<String> names = new ArrayList<>();
        for (String l : Files.readAllLines(Paths.get(a[1]))) {
            long t = Long.parseLong(l.replaceAll(".*\"t_ns\": (\\d+).*", "$1"));
            marks.add(new long[] {t}); names.add(l.replaceAll(".*\"marker\": \"([a-z_]+)\".*", "$1"));
        }
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> { try (Socket c = ss.accept(); OutputStream o = c.getOutputStream()) {
            for (int i = 0; i < raw.length; i += 1500) o.write(raw, i, Math.min(1500, raw.length - i)); } catch (IOException e) { throw new UncheckedIOException(e); } });
        srv.start();
        Socket s = new Socket(); s.connect(ss.getLocalSocketAddress());
        XrealOneProtocol.Reader r = new XrealOneProtocol.Reader(new BufferedInputStream(s.getInputStream()));
        XrealProtocol.Sample x = new XrealProtocol.Sample();
        Mahony m = new Mahony(); XrealImu.BiasTracker bias = new XrealImu.BiasTracker();
        long t0 = -1, last = 0; int n = 0; double accMag = 0;
        int seg = 0; double hStart = 0, hMin = 1e9, hMax = -1e9, aMin = 1e9, aMax = -1e9, rollMax = 0;
        Map<String, double[]> res = new LinkedHashMap<>();
        while (r.next(x)) {
            if (t0 < 0) t0 = x.timestampNs;
            float dt = last == 0 ? 0 : (x.timestampNs - last) / 1e9f; last = x.timestampNs;
            bias.add(x, dt);
            m.update(x.gx - bias.x, x.gy - bias.y, x.gz - bias.z, x.ax, x.ay, x.az, dt);
            accMag += Math.sqrt(x.ax*x.ax + x.ay*x.ay + x.az*x.az); n++;
            long t = x.timestampNs - t0;
            while (seg + 1 < marks.size() && t >= marks.get(seg + 1)[0]) {
                res.put(names.get(seg), new double[] {hMin, hMax, aMin, aMax});
                seg++; hStart = heading(m.q); hMin = 1e9; hMax = -1e9; aMin = 1e9; aMax = -1e9;
            }
            if (t < 2_000_000_000L) continue;
            double dh = ((heading(m.q) - hStart) % 360 + 540) % 360 - 180, al = Astro.forwardAltitudeDeg(m.q);
            hMin = Math.min(hMin, dh); hMax = Math.max(hMax, dh); aMin = Math.min(aMin, al); aMax = Math.max(aMax, al);
        }
        System.out.printf("samples %d  mean |accel| %.2f m/s^2  gyro bias calibrated %s (%.4f %.4f %.4f)%n", n, accMag / n, bias.calibrated, bias.x, bias.y, bias.z);
        System.out.println("segment        heading-change min..max   altitude min..max");
        for (Map.Entry<String, double[]> e : res.entrySet())
            System.out.printf("%-14s %7.1f .. %6.1f        %6.1f .. %6.1f%n", e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2], e.getValue()[3]);
        double[] yl = res.get("yaw_left"), yr = res.get("yaw_right"), pu = res.get("pitch_up"), pd = res.get("pitch_down"), sc = res.get("still_center");
        int fails = 0;
        fails += check("still (after 2 s settle): altitude within 10 deg of level", Math.abs(sc[2]) < 10 && Math.abs(sc[3]) < 10);
        double[] se = res.get("still_end");
        if (se != null) fails += check("still_end: level again", Math.abs(se[2]) < 15 && Math.abs(se[3]) < 15);
        fails += check("yaw_left turns heading left (negative)", yl[0] < -20 && yl[1] < 10);
        fails += check("yaw_right turns heading right (positive)", yr[1] > 20 && yr[0] > -10);
        fails += check("pitch_up raises altitude", pu[3] > sc[3] + 15);
        fails += check("pitch_down lowers altitude", pd[2] < -15);
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
    static double heading(float[] q) { return Astro.forwardHeadingDeg(q); }
    static int check(String n, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + n); return ok ? 0 : 1; }
}

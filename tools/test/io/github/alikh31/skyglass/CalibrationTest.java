package io.github.alikh31.skyglass;

import java.io.*;
import java.nio.file.*;

public class CalibrationTest {
    static int fails;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (!ok) fails++; }

    public static void main(String[] a) throws Exception {
        byte[] stream = Files.readAllBytes(Paths.get(a[0]));
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        String json = GlassesCalibration.fetchFactoryJson(new ByteArrayInputStream(stream), sent);
        byte[] req = sent.toByteArray();
        check("request frame", req.length == 12 && (req[0] & 0xff) == 0x27 && (req[1] & 0xff) == 0x1f && req[5] == 6 && (req[6] & 0x80) != 0 && req[10] == 0x18 && req[11] == 0, "");
        GlassesCalibration c = GlassesCalibration.fromJson(json);
        System.out.println(c.describe());
        check("vfov ~24.7", Math.abs(c.verticalFovDeg() - 24.7) < 0.1, "" + c.verticalFovDeg());
        check("hfov ~42.2", Math.abs(c.horizontalFovDeg() - 42.17) < 0.1, "" + c.horizontalFovDeg());

        // A point on the eye's optical axis must project onto the principal point (cx, cy).
        float[] p = new float[16];
        c.projection(p, 1920, 1080, 0.1f, 10f);
        float[] v = {0, 0, -1, 1}, clip = new float[4];
        for (int r = 0; r < 4; r++) for (int k = 0; k < 4; k++) clip[r] += p[k * 4 + r] * v[k];
        double u = (clip[0] / clip[3] + 1) / 2 * 1920, vv = (1 - clip[1] / clip[3]) / 2 * 1080;
        check("axis -> principal point", Math.abs(u - c.cx) < 0.01 && Math.abs(vv - c.cy) < 0.01, u + "," + vv + " vs " + c.cx + "," + c.cy);
        // A point 10° up must land fy*tan(10°) pixels above cy.
        float[] up = {0, (float) Math.sin(Math.toRadians(10)), (float) -Math.cos(Math.toRadians(10)), 1}; clip = new float[4];
        for (int r = 0; r < 4; r++) for (int k = 0; k < 4; k++) clip[r] += p[k * 4 + r] * up[k];
        double v10 = (1 - clip[1] / clip[3]) / 2 * 1080;
        check("10° up -> fy·tan10 above centre", Math.abs((c.cy - v10) - c.fy * Math.tan(Math.toRadians(10))) < 0.05, "" + (c.cy - v10));

        // Camera->body: eye looking along sensor +z (forward) must look along body -z.
        GlassesCalibration tilt = new GlassesCalibration(1920, 1080, 2000, 2000, 960, 540,
                new double[] {Math.cos(Math.toRadians(15)), Math.sin(Math.toRadians(15)), 0, 0});
        float[] q = tilt.cameraToBody(), r = new float[9];
        Astro.quatToRows(q, r);
        double fy = -r[5], fz = -r[8];
        // R_x(+30°)·(0,0,1) = (0,-sin30,cos30): toward sensor -y, which is up.
        check("+30° about sensor x (forward toward -y = up) -> camera looks 30° up in body", Math.abs(Math.toDegrees(Math.atan2(fy, -fz)) - 30) < 0.01,
              "" + Math.toDegrees(Math.atan2(fy, -fz)));
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails);
    }
}

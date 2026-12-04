package io.github.alikh31.skyglass;

public class LogicTest {
    static int fails = 0;
    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + "  " + detail);
        if (!ok) fails++;
    }
    static void put24(byte[] b, int o, int v) { b[o] = (byte) v; b[o+1] = (byte) (v >> 8); b[o+2] = (byte) (v >> 16); }
    static void put16(byte[] b, int o, int v) { b[o] = (byte) v; b[o+1] = (byte) (v >> 8); }
    static void put32(byte[] b, int o, long v) { for (int i = 0; i < 4; i++) b[o+i] = (byte) (v >> (8*i)); }

    public static void main(String[] a) {
        byte[] p = XrealProtocol.command(0x19, new byte[] {1});
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 12; i++) hex.append(String.format("%02x", p[i]));
        System.out.println("CMD " + hex);
        check("cmd header", (p[0] & 0xff) == 0xaa && p[5] == 4 && p[6] == 0 && p[7] == 0x19 && p[8] == 1, hex.toString());

        byte[] r = new byte[64];
        r[0] = 1; r[1] = 2;
        put32(r, 4, 1_000_000_000L);
        put16(r, 12, 1); put32(r, 14, 100);
        put24(r, 18, 1000); put24(r, 21, -2000); put24(r, 24, 3000);   // gx=10, gy=-20, gz=30 deg/s
        put16(r, 27, 1); put32(r, 29, 1000);
        put24(r, 33, 0); put24(r, 36, 0); put24(r, 39, 1000);          // az=1g (raw)
        XrealProtocol.Sample s = new XrealProtocol.Sample();
        boolean ok = XrealProtocol.parse(r, 64, s);
        double d = Math.PI / 180;
        check("parse gyro RUB", ok && Math.abs(s.gx + 10*d) < 1e-5 && Math.abs(s.gy - 30*d) < 1e-5 && Math.abs(s.gz + 20*d) < 1e-5,
              s.gx/d + "," + s.gy/d + "," + s.gz/d);
        check("parse accel RUB", Math.abs(s.ay - 9.81) < 1e-4 && s.ax == 0 && s.az == 0, s.ax + "," + s.ay + "," + s.az);
        check("timestamp", s.timestampNs == 1_000_000_000L, "" + s.timestampNs);
        check("i24 sign", XrealProtocol.i24(new byte[] {(byte)0xff,(byte)0xff,(byte)0xff}, 0) == -1, "");
        check("ultra iface", XrealProtocol.imuInterface(0x0426) == 2 && XrealProtocol.imuInterface(0x0424) == 3, "");
        check("air vfov", Math.abs(XrealProtocol.verticalFovDeg(0x0424) - 23.5) < 0.5, "" + XrealProtocol.verticalFovDeg(0x0424));

        Mahony m = new Mahony();
        for (int i = 0; i < 1000; i++) m.update(0, 0, 0, 0, 9.81f, 0, 0.002f);
        for (int i = 0; i < 2000; i++) m.update(0, 0, 0, 0, 9.81f, 0, 0.002f);
        check("level -> horizon", Math.abs(Astro.forwardAltitudeDeg(m.q)) < 1.0, "alt=" + Astro.forwardAltitudeDeg(m.q));
        double h0 = Astro.forwardHeadingDeg(m.q);
        for (int i = 0; i < 500; i++) m.update(0, (float) (90 * d), 0, 0, 9.81f, 0, 0.002f);
        double h1 = Astro.forwardHeadingDeg(m.q);
        double turn = ((h1 - h0) % 360 + 540) % 360 - 180;
        check("yaw left 90", Math.abs(turn + 90) < 2, "h0=" + h0 + " h1=" + h1 + " turn=" + turn);
        for (int i = 0; i < 250; i++) m.update((float) (90 * d), 0, 0, 0, 9.81f, 0, 0.002f);
        double alt = Astro.forwardAltitudeDeg(m.q);
        check("pitch up ~45 (accel fights it a little)", alt > 35 && alt < 46, "alt=" + alt);

        float[] e = new float[3], mat = new float[16];
        Astro.equatorial(37.95, 89.26, e, 0);
        Astro.equatorialToEnu(123.0, 50.11, mat);
        float up = mat[2]*e[0] + mat[6]*e[1] + mat[10]*e[2];
        check("polaris alt ~ lat", Math.abs(Math.toDegrees(Math.asin(up)) - 50.11) < 1.0, "alt=" + Math.toDegrees(Math.asin(up)));
        Astro.equatorial(101.29, -16.72, e, 0);
        Astro.equatorialToEnu(101.29, 50.11, mat);
        float E = mat[0]*e[0] + mat[4]*e[1] + mat[8]*e[2], N = mat[1]*e[0] + mat[5]*e[1] + mat[9]*e[2], U = mat[2]*e[0] + mat[6]*e[1] + mat[10]*e[2];
        check("sirius transit due south", Math.abs(E) < 1e-4 && N < 0 && Math.abs(Math.toDegrees(Math.asin(U)) - 23.17) < 0.1,
              "E=" + E + " N=" + N + " alt=" + Math.toDegrees(Math.asin(U)));
        double lst = Astro.localSiderealDeg(946728000000L, 0);
        check("GMST J2000", Math.abs(lst - 280.46) < 0.01, "" + lst);
        float[] id = {1, 0, 0, 0};
        check("identity looks down", Math.abs(Astro.forwardAltitudeDeg(id) + 90) < 1e-3, "");
        float[] yq = Astro.yawQuat(Math.toRadians(30)), out = new float[4], lvl = {(float) Math.cos(Math.PI/4), (float) Math.sin(Math.PI/4), 0, 0};
        Astro.quatMul(yq, lvl, out);
        check("level phone faces north, yaw +30 => heading 330", Math.abs(Astro.forwardHeadingDeg(lvl)) < 1e-3 && Math.abs(Astro.forwardHeadingDeg(out) - 330) < 1e-3,
              Astro.forwardHeadingDeg(lvl) + " " + Astro.forwardHeadingDeg(out));
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}

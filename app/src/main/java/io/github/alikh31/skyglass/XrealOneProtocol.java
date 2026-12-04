package io.github.alikh31.skyglass;

import java.io.IOException;
import java.io.InputStream;

/**
 * XREAL One / One Pro sensor stream. The glasses expose a USB network adapter and serve the IMU on
 * TCP 169.254.2.1:52998 as frames of {@code magic u16 BE | length u32 BE | payload}; sensor frames have
 * magic 0x2836 and a 128-byte payload. Community reverse engineering (xreal-spatial-desk BRIEF.md,
 * One-Pro-IMU-Retriever-Demo); not an official XREAL interface.
 */
final class XrealOneProtocol {
    private XrealOneProtocol() {}

    static final String[] HOSTS = {"169.254.2.1", "169.254.1.1"};
    static final int SENSOR_PORT = 52998;
    static final int MAGIC_SENSOR = 0x2836;
    static final int KIND_IMU = 0x0B, KIND_MAG = 0x04;
    private static final int MAX_PAYLOAD = 4 << 20;

    static final int PID_ONE_PRO = 0x0436, PID_ONE = 0x0438;

    static String modelName(int pid) {
        switch (pid) {
            case PID_ONE_PRO: return "XREAL One Pro";
            case PID_ONE: return "XREAL One";
            default: return String.format(java.util.Locale.ROOT, "XREAL 0x%04x (One protocol)", pid);
        }
    }

    /** From the published diagonal FOV (One 50°, One Pro 57°) of a 16:9 panel. */
    static float verticalFovDeg(int pid) {
        double diag = pid == PID_ONE ? 50.0 : 57.0;
        double t = Math.tan(Math.toRadians(diag / 2)) * 9.0 / Math.hypot(16, 9);
        return (float) Math.toDegrees(2 * Math.atan(t));
    }

    /** Reads frames from a blocking stream and yields IMU samples (Right-Up-Back frame, rad/s, m/s²). */
    interface MagListener {
        /** Magnetometer sample in the body frame (Right-Up-Back), sensor units (about µT), uncalibrated. */
        void onMag(float x, float y, float z, long timestampNs);
    }

    static final class Reader {
        /** Receives the magnetometer samples interleaved with the IMU stream (about 400 Hz). */
        MagListener mag;
        private final InputStream in;
        private final byte[] header = new byte[6];
        private byte[] payload = new byte[256];

        Reader(InputStream in) { this.in = in; }

        /** Blocks until the next IMU sample; returns false at end of stream. */
        boolean next(XrealProtocol.Sample s) throws IOException {
            while (true) {
                if (!readFully(header, 6)) return false;
                int magic = (header[0] & 0xff) << 8 | (header[1] & 0xff);
                long len = ((long) (header[2] & 0xff) << 24) | (header[3] & 0xff) << 16 | (header[4] & 0xff) << 8 | (header[5] & 0xff);
                if (len > MAX_PAYLOAD) throw new IOException("stream desynchronised (length " + len + ")");
                if (payload.length < len) payload = new byte[(int) len];
                if (!readFully(payload, (int) len)) return false;
                if (magic != MAGIC_SENSOR) continue;
                if (parse(payload, (int) len, s)) return true;
                if (mag != null) parseMag(payload, (int) len, mag);
            }
        }

        private boolean readFully(byte[] b, int n) throws IOException {
            int off = 0;
            while (off < n) {
                int r = in.read(b, off, n - off);
                if (r < 0) return false;
                off += r;
            }
            return true;
        }
    }

    /** Payload: u64 LE timestamp ns @8, u32 LE kind @24, f32 LE gyro xyz @28, accel xyz @40. Sensor axes X right, Y down, Z forward. */
    static boolean parse(byte[] p, int len, XrealProtocol.Sample s) {
        if (len < 52 || XrealProtocol.u32(p, 24) != KIND_IMU) return false;
        float gx = f32(p, 28), gy = f32(p, 32), gz = f32(p, 36);
        float ax = f32(p, 40), ay = f32(p, 44), az = f32(p, 48);
        if (Float.isNaN(gx + gy + gz + ax + ay + az)) return false;
        s.timestampNs = XrealProtocol.u64(p, 8);
        s.gx = gx; s.gy = -gy; s.gz = -gz;
        s.ax = ax; s.ay = -ay; s.az = -az;
        return true;
    }

    /**
     * Magnetometer payload: f32 LE x, y, z @52. The magnetometer chip is mounted turned relative to the IMU
     * (factory config gyro_q_mag): IMU x = mag y, IMU y = −mag z, IMU z = −mag x. Found on a recording as the
     * one axis assignment of the 24 for which the field stays fixed in the world as the head turns (MagTest).
     */
    static boolean parseMag(byte[] p, int len, MagListener l) {
        if (len < 64 || XrealProtocol.u32(p, 24) != KIND_MAG) return false;
        float mx = f32(p, 52), my = f32(p, 56), mz = f32(p, 60);
        if (Float.isNaN(mx + my + mz)) return false;
        float[] imu = new float[3];
        magToImu(mx, my, mz, imu);
        l.onMag(imu[0], -imu[1], -imu[2], XrealProtocol.u64(p, 8));
        return true;
    }

    /** Signed axis permutation from magnetometer to IMU sensor axes; index into MAG_AXES. */
    static int magAxes = 7;
    static final int[][] MAG_AXES = axisRotations();

    static void magToImu(float x, float y, float z, float[] out) {
        float[] m = {x, y, z};
        int[] a = MAG_AXES[magAxes];
        for (int i = 0; i < 3; i++) out[i] = a[i * 2 + 1] * m[a[i * 2]];
    }

    /** The 24 proper rotations that map axes onto axes: {srcAxis, sign} per output axis. */
    private static int[][] axisRotations() {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int[][] perms = {{0, 1, 2}, {1, 2, 0}, {2, 0, 1}, {0, 2, 1}, {2, 1, 0}, {1, 0, 2}};
        for (int pi = 0; pi < 6; pi++)
            for (int sg = 0; sg < 8; sg++) {
                int sx = (sg & 1) == 0 ? 1 : -1, sy = (sg & 2) == 0 ? 1 : -1, sz = (sg & 4) == 0 ? 1 : -1;
                int parity = pi < 3 ? 1 : -1;
                if (parity * sx * sy * sz != 1) continue;
                out.add(new int[] {perms[pi][0], sx, perms[pi][1], sy, perms[pi][2], sz});
            }
        return out.toArray(new int[0][]);
    }

    static float f32(byte[] b, int o) { return Float.intBitsToFloat((int) XrealProtocol.u32(b, o)); }
}

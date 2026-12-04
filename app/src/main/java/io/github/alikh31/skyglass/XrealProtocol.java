package io.github.alikh31.skyglass;

import java.util.zip.CRC32;

/**
 * XREAL Air family IMU HID protocol (Air, Air 2, Air 2 Pro, Air 2 Ultra). Mirrors the open-source
 * drivers ar-drivers-rs and nrealAirLinuxDriver. Body frame of the parsed sample is Right-Up-Back.
 */
final class XrealProtocol {
    private XrealProtocol() {}

    static final int VENDOR_ID = 0x3318;
    static final int PID_AIR = 0x0424, PID_AIR2 = 0x0428, PID_AIR2_PRO = 0x0432, PID_AIR2_ULTRA = 0x0426;
    static final int CMD_IMU_STREAM = 0x19;

    static boolean isAirFamily(int vid, int pid) {
        return vid == VENDOR_ID && (pid == PID_AIR || pid == PID_AIR2 || pid == PID_AIR2_PRO || pid == PID_AIR2_ULTRA);
    }

    static int imuInterface(int pid) { return pid == PID_AIR2_ULTRA ? 2 : 3; }

    static int packetSize(int pid) { return pid == PID_AIR2_ULTRA ? 0x200 : 0x40; }

    static String modelName(int pid) {
        switch (pid) {
            case PID_AIR: return "XREAL Air";
            case PID_AIR2: return "XREAL Air 2";
            case PID_AIR2_PRO: return "XREAL Air 2 Pro";
            case PID_AIR2_ULTRA: return "XREAL Air 2 Ultra";
            default: return String.format("XREAL 0x%04x", pid);
        }
    }

    /** Vertical field of view of one eye's display, from the published diagonal FOV of a 16:9 panel. */
    static float verticalFovDeg(int pid) {
        double diag = pid == PID_AIR2_ULTRA ? 52.0 : 46.0;
        double t = Math.tan(Math.toRadians(diag / 2)) * 9.0 / Math.hypot(16, 9);
        return (float) Math.toDegrees(2 * Math.atan(t));
    }

    /** 64-byte command: 0xAA, crc32 LE, length LE (= data + 3), cmd id, data. CRC covers length..data. */
    static byte[] command(int cmd, byte[] data) {
        byte[] p = new byte[64];
        int len = data.length + 3;
        p[0] = (byte) 0xAA;
        p[5] = (byte) len;
        p[6] = (byte) (len >> 8);
        p[7] = (byte) cmd;
        System.arraycopy(data, 0, p, 8, data.length);
        CRC32 crc = new CRC32();
        crc.update(p, 5, len);
        long c = crc.getValue();
        for (int i = 0; i < 4; i++) p[1 + i] = (byte) (c >> (8 * i));
        return p;
    }

    static final class Sample {
        long timestampNs;
        float gx, gy, gz;
        float ax, ay, az;
    }

    static boolean isImuReport(byte[] b, int len) {
        return len >= 42 && b[0] == 0x01 && b[1] == 0x02;
    }

    /** Parses an IMU report into rad/s and m/s^2 in the Right-Up-Back frame. */
    static boolean parse(byte[] b, int len, Sample s) {
        if (!isImuReport(b, len)) return false;
        s.timestampNs = u64(b, 4);
        float gMul = u16(b, 12), gDiv = u32(b, 14);
        float aMul = u16(b, 27), aDiv = u32(b, 29);
        if (gDiv == 0 || aDiv == 0) return false;
        float gx = i24(b, 18) * gMul / gDiv, gy = i24(b, 21) * gMul / gDiv, gz = i24(b, 24) * gMul / gDiv;
        float ax = i24(b, 33) * aMul / aDiv, ay = i24(b, 36) * aMul / aDiv, az = i24(b, 39) * aMul / aDiv;
        float d2r = (float) (Math.PI / 180);
        s.gx = -gx * d2r; s.gy = gz * d2r; s.gz = gy * d2r;
        s.ax = -ax * 9.81f; s.ay = az * 9.81f; s.az = ay * 9.81f;
        return true;
    }

    static int u16(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8; }

    static long u32(byte[] b, int o) { return (u16(b, o) | (long) u16(b, o + 2) << 16) & 0xffffffffL; }

    static long u64(byte[] b, int o) { return u32(b, o) | u32(b, o + 4) << 32; }

    static int i24(byte[] b, int o) { return ((b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | b[o + 2] << 16); }
}

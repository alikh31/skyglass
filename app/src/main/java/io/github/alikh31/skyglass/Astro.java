package io.github.alikh31.skyglass;

/** Sky geometry. World frame is ENU (x east, y north, z up), the same frame Android's rotation vector uses. */
final class Astro {
    private Astro() {}

    static double julianDay(long unixMillis) {
        return unixMillis / 86400000.0 + 2440587.5;
    }

    /** Local sidereal time in degrees, longitude east-positive. */
    static double localSiderealDeg(long unixMillis, double lonDeg) {
        double d = julianDay(unixMillis) - 2451545.0;
        double gmst = 280.46061837 + 360.98564736629 * d;
        double lst = (gmst + lonDeg) % 360.0;
        return lst < 0 ? lst + 360.0 : lst;
    }

    /** Unit vector in the equatorial frame (x toward the vernal equinox, z toward the north celestial pole). */
    static void equatorial(double raDeg, double decDeg, float[] out, int off) {
        double ra = Math.toRadians(raDeg), dec = Math.toRadians(decDeg);
        out[off] = (float) (Math.cos(dec) * Math.cos(ra));
        out[off + 1] = (float) (Math.cos(dec) * Math.sin(ra));
        out[off + 2] = (float) Math.sin(dec);
    }

    /** Column-major 4x4 matrix taking equatorial unit vectors to ENU for an observer at latDeg. */
    static void equatorialToEnu(double lstDeg, double latDeg, float[] m) {
        double l = Math.toRadians(lstDeg), p = Math.toRadians(latDeg);
        double sl = Math.sin(l), cl = Math.cos(l), sp = Math.sin(p), cp = Math.cos(p);
        double[][] r = {
                {-sl, cl, 0},
                {-sp * cl, -sp * sl, cp},
                {cp * cl, cp * sl, sp},
        };
        java.util.Arrays.fill(m, 0f);
        for (int row = 0; row < 3; row++)
            for (int col = 0; col < 3; col++)
                m[col * 4 + row] = (float) r[row][col];
        m[15] = 1f;
    }

    /** Body-to-world rotation matrix (row-major 3x3) from a unit quaternion (w, x, y, z). */
    static void quatToRows(float[] q, float[] r) {
        float w = q[0], x = q[1], y = q[2], z = q[3];
        r[0] = 1 - 2 * (y * y + z * z); r[1] = 2 * (x * y - w * z);     r[2] = 2 * (x * z + w * y);
        r[3] = 2 * (x * y + w * z);     r[4] = 1 - 2 * (x * x + z * z); r[5] = 2 * (y * z - w * x);
        r[6] = 2 * (x * z - w * y);     r[7] = 2 * (y * z + w * x);     r[8] = 1 - 2 * (x * x + y * y);
    }

    /** Column-major view matrix (world to eye) for a body-to-world quaternion; the eye looks along body -Z. */
    static void viewFromQuat(float[] q, float[] view) {
        float[] r = new float[9];
        quatToRows(q, r);
        java.util.Arrays.fill(view, 0f);
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
                view[j * 4 + i] = r[j * 3 + i];
        view[15] = 1f;
    }

    /** Compass heading (degrees clockwise from north) of the body's -Z axis. */
    static double forwardHeadingDeg(float[] q) {
        float[] r = new float[9];
        quatToRows(q, r);
        double east = -r[2], north = -r[5];
        double h = Math.toDegrees(Math.atan2(east, north));
        return h < 0 ? h + 360 : h;
    }

    /** Altitude (degrees above the horizon) of the body's -Z axis. */
    static double forwardAltitudeDeg(float[] q) {
        float[] r = new float[9];
        quatToRows(q, r);
        return Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, -r[8]))));
    }

    /** out = a ⊗ b. */
    static void quatMul(float[] a, float[] b, float[] out) {
        float w = a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3];
        float x = a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2];
        float y = a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1];
        float z = a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0];
        out[0] = w; out[1] = x; out[2] = y; out[3] = z;
    }

    /** Rotation about world up by angleRad (counter-clockwise seen from above). */
    static float[] yawQuat(double angleRad) {
        return new float[] {(float) Math.cos(angleRad / 2), 0, 0, (float) Math.sin(angleRad / 2)};
    }

    /** out = q ⊗ exp(ω·dt): q advanced by the body-frame angular rate ω (rad/s) over dt seconds. */
    static void predict(float[] q, float wx, float wy, float wz, float dt, float[] out) {
        float ax = wx * dt, ay = wy * dt, az = wz * dt;
        float angle = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        float[] d = {1, 0, 0, 0};
        if (angle > 1e-9f) {
            float s = (float) Math.sin(angle / 2) / angle;
            d[0] = (float) Math.cos(angle / 2); d[1] = ax * s; d[2] = ay * s; d[3] = az * s;
        }
        quatMul(q, d, out);
    }

    /** Angle between two unit quaternions, degrees. */
    static double angleDeg(float[] a, float[] b) {
        double dot = Math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]);
        return Math.toDegrees(2 * Math.acos(Math.min(1, dot)));
    }

    /** Head roll in degrees, positive with the right ear down. */
    static double rollDeg(float[] q) {
        float[] r = new float[9];
        quatToRows(q, r);
        return Math.toDegrees(Math.atan2(-r[6], r[7]));
    }
}

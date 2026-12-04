package io.github.alikh31.skyglass;

/**
 * Gyro + accelerometer fusion (Mahony). The quaternion maps body to a gravity-aligned world frame
 * with z up; yaw is relative (no magnetometer) and is pinned to a compass heading by recentering.
 */
final class Mahony {
    final float[] q = {1, 0, 0, 0};
    private float ix, iy, iz;
    private double settleSec;
    private static final float KP = 0.6f, KP_SETTLE = 6f, KI = 0.02f;

    /** gyro in rad/s, accel in any unit (direction only), dt in seconds, body frame Right-Up-Back. */
    void update(float gx, float gy, float gz, float ax, float ay, float az, float dt) {
        if (dt <= 0 || dt > 0.1f) return;
        float norm = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        if (norm > 1e-6f) {
            ax /= norm; ay /= norm; az /= norm;
            float q0 = q[0], q1 = q[1], q2 = q[2], q3 = q[3];
            float vx = 2 * (q1 * q3 - q0 * q2);
            float vy = 2 * (q0 * q1 + q2 * q3);
            float vz = q0 * q0 - q1 * q1 - q2 * q2 + q3 * q3;
            float ex = ay * vz - az * vy, ey = az * vx - ax * vz, ez = ax * vy - ay * vx;
            boolean settling = settleSec < 1.0;
            float kp = settling ? KP_SETTLE : KP;
            if (!settling) { ix += KI * ex * dt; iy += KI * ey * dt; iz += KI * ez * dt; }
            gx += kp * ex + ix; gy += kp * ey + iy; gz += kp * ez + iz;
        }
        settleSec += dt;
        float h = 0.5f * dt, q0 = q[0], q1 = q[1], q2 = q[2], q3 = q[3];
        q[0] += (-q1 * gx - q2 * gy - q3 * gz) * h;
        q[1] += (q0 * gx + q2 * gz - q3 * gy) * h;
        q[2] += (q0 * gy - q1 * gz + q3 * gx) * h;
        q[3] += (q0 * gz + q1 * gy - q2 * gx) * h;
        float n = (float) Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        for (int i = 0; i < 4; i++) q[i] /= n;
    }
}

package io.github.alikh31.skyglass;

/**
 * Kalman smoothing of head orientation with a constant-angular-velocity model, one 2-state filter
 * [angle, rate] per body axis in error-state form around the smoothed quaternion. Measurements: the fused
 * orientation (angle) and the bias-corrected gyro (rate). Process noise is angular acceleration, so steady
 * turns pass through with little lag while small jitter is averaged out; the rate estimate also feeds
 * pose prediction.
 */
final class HeadSmoother {
    /** Presets: angular-acceleration noise (rad/s²), angle measurement noise (rad), gyro noise (rad/s). Lower accel = smoother. */
    /** Chosen by SmootherTest on a real XREAL One capture (frame jitter vs. motion error). */
    static float[][] PRESETS = {{0, 0, 0}, {200f, 0.002f, 0.2f}, {50f, 0.002f, 0.5f}};
    static final String[] NAMES = {"off", "light", "strong"};

    final float[] q = {1, 0, 0, 0};
    final float[] rate = new float[3];
    private final float[][] p = new float[3][4];
    private boolean init;
    private int preset = -1;
    private final float[] tmp = new float[4], inv = new float[4];

    /** Updates with the fused body-to-world q and gyro w (rad/s, body). Returns false when smoothing is off. */
    boolean update(float[] fused, float wx, float wy, float wz, float dt, int presetIdx) {
        if (presetIdx <= 0) { preset = presetIdx; init = false; return false; }
        if (presetIdx != preset || !init || dt <= 0 || dt > 0.1f) {
            preset = presetIdx;
            System.arraycopy(fused, 0, q, 0, 4);
            rate[0] = wx; rate[1] = wy; rate[2] = wz;
            for (float[] pp : p) { pp[0] = 1e-4f; pp[1] = 0; pp[2] = 0; pp[3] = 1e-2f; }
            init = true;
            return true;
        }
        float sa = PRESETS[preset][0], st = PRESETS[preset][1];
        float sr = PRESETS[preset][2], qa = sa * sa, rTheta = st * st, rRate = sr * sr;

        // Predict: rotate by the estimated rate.
        Astro.predict(q, rate[0], rate[1], rate[2], dt, tmp);
        System.arraycopy(tmp, 0, q, 0, 4);

        // Angle innovation: small rotation from the smoothed to the fused orientation, body frame.
        inv[0] = q[0]; inv[1] = -q[1]; inv[2] = -q[2]; inv[3] = -q[3];
        Astro.quatMul(inv, fused, tmp);
        float sgn = tmp[0] < 0 ? -2f : 2f;
        float[] zAngle = {tmp[1] * sgn, tmp[2] * sgn, tmp[3] * sgn};
        float[] zRate = {wx, wy, wz};

        float dt2 = dt * dt, dt3 = dt2 * dt, dt4 = dt3 * dt;
        float[] corr = new float[3];
        for (int i = 0; i < 3; i++) {
            float[] P = p[i];
            // P = F P F^T + Q, F = [[1, dt], [0, 1]], state angle reset to 0 after each injection.
            float p00 = P[0] + dt * (P[2] + P[1]) + dt2 * P[3] + qa * dt4 / 4;
            float p01 = P[1] + dt * P[3] + qa * dt3 / 2;
            float p10 = P[2] + dt * P[3] + qa * dt3 / 2;
            float p11 = P[3] + qa * dt2;
            // Sequential updates: angle (H = [1 0]), then rate (H = [0 1]).
            float x0 = 0, x1 = rate[i];
            float s = p00 + rTheta, k0 = p00 / s, k1 = p10 / s, y = zAngle[i] - x0;
            x0 += k0 * y; x1 += k1 * y;
            float n00 = (1 - k0) * p00, n01 = (1 - k0) * p01, n10 = p10 - k1 * p00, n11 = p11 - k1 * p01;
            s = n11 + rRate; k0 = n01 / s; k1 = n11 / s; y = zRate[i] - x1;
            x0 += k0 * y; x1 += k1 * y;
            P[0] = n00 - k0 * n10; P[1] = n01 - k0 * n11; P[2] = n10 - k1 * n10; P[3] = n11 - k1 * n11;
            corr[i] = x0;
            rate[i] = x1;
        }
        // Inject the angle correction into the smoothed quaternion.
        float ang = (float) Math.sqrt(corr[0] * corr[0] + corr[1] * corr[1] + corr[2] * corr[2]);
        if (ang > 1e-9f) {
            float sh = (float) Math.sin(ang / 2) / ang;
            float[] d = {(float) Math.cos(ang / 2), corr[0] * sh, corr[1] * sh, corr[2] * sh};
            Astro.quatMul(q, d, tmp);
            float n = (float) Math.sqrt(tmp[0] * tmp[0] + tmp[1] * tmp[1] + tmp[2] * tmp[2] + tmp[3] * tmp[3]);
            for (int k = 0; k < 4; k++) q[k] = tmp[k] / n;
        }
        return true;
    }
}

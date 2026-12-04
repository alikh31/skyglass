package io.github.alikh31.skyglass;

/**
 * Compass from the glasses' magnetometer. The sensor is uncalibrated (the glasses' own magnets add a constant
 * offset), so the offset is learned while the head moves: with the right offset b, the field R·(m − b) is the
 * same vector c in the world frame for every head orientation R. That is linear in (b, c) and is solved by
 * least squares over orientations at least 2° apart. Output: the heading of magnetic north in the fusion's
 * world frame (whose yaw is arbitrary and drifts), low-passed over 2 s.
 */
final class MagCompass {
    private static final double FORGET = 0.9985, PRIOR = 15, HEADING_TAU_S = 2.0;

    final float[] bias = new float[3];
    private final double[] c = new double[3];
    private double n;
    private final double[][] sR = new double[3][3];
    private final double[] sM = new double[3], sY = new double[3];
    private final float[] lastQ = {2, 0, 0, 0}, r = new float[9];
    private final boolean[] yawBins = new boolean[36];
    private int yawBinCount, added, sinceSolve;
    private boolean solved, hadPrior;
    private double hx, hy, resid2 = -1;
    private long lastNs;

    /** Heading (degrees clockwise from the world frame's +y) of magnetic north, valid when calibrated(). */
    volatile double northHeadingDeg;
    volatile double fieldStrength, dipDeg, residualDeg = -1;
    private volatile boolean calibrated;

    MagCompass() { }

    /** Starts from an offset learned in an earlier session. */
    MagCompass(float[] savedBias) {
        System.arraycopy(savedBias, 0, bias, 0, 3);
        hadPrior = true;
    }

    boolean calibrated() { return calibrated; }

    int coverageDeg() { return yawBinCount * 10; }

    /** q: fused head orientation (w, x, y, z), body to world. m: magnetometer in the same body axes. */
    void add(float[] q, float mx, float my, float mz, long timeNs) {
        Astro.quatToRows(q, r);
        double dot = Math.abs(q[0] * lastQ[0] + q[1] * lastQ[1] + q[2] * lastQ[2] + q[3] * lastQ[3]);
        if (dot < Math.cos(Math.toRadians(1.0))) {
            System.arraycopy(q, 0, lastQ, 0, 4);
            n = n * FORGET + 1;
            double[] m = {mx, my, mz};
            for (int i = 0; i < 3; i++) {
                double y = r[i * 3] * mx + r[i * 3 + 1] * my + r[i * 3 + 2] * mz;
                sM[i] = sM[i] * FORGET + m[i];
                sY[i] = sY[i] * FORGET + y;
                for (int j = 0; j < 3; j++) sR[i][j] = sR[i][j] * FORGET + r[i * 3 + j];
            }
            int bin = (int) (Astro.forwardHeadingDeg(q) / 10) % 36;
            if (!yawBins[bin]) { yawBins[bin] = true; yawBinCount++; }
            added++;
            if (++sinceSolve >= 10 && added >= 20) { solve(); sinceSolve = 0; }
        }
        double vx = 0, vy = 0, vz = 0;
        float bx = mx - bias[0], by = my - bias[1], bz = mz - bias[2];
        vx = r[0] * bx + r[1] * by + r[2] * bz;
        vy = r[3] * bx + r[4] * by + r[5] * bz;
        vz = r[6] * bx + r[7] * by + r[8] * bz;
        double horiz = Math.hypot(vx, vy);
        if (horiz < 1e-6) return;
        double dt = lastNs == 0 ? 0 : Math.max(0, Math.min(0.5, (timeNs - lastNs) / 1e9));
        lastNs = timeNs;
        double a = lastNs == 0 || (hx == 0 && hy == 0) ? 1 : dt / (HEADING_TAU_S + dt);
        if (solved) {
            double ch = Math.hypot(c[0], c[1]);
            if (ch > 1e-6) {
                double err = Math.toDegrees(Math.atan2(vx * c[1] - vy * c[0], vx * c[0] + vy * c[1]));
                resid2 = resid2 < 0 ? err * err : resid2 + Math.min(1, dt / 4.0 + 0.002) * (err * err - resid2);
                residualDeg = Math.sqrt(resid2);
            }
        }
        hx += a * (vx / horiz - hx);
        hy += a * (vy / horiz - hy);
        northHeadingDeg = (Math.toDegrees(Math.atan2(hx, hy)) + 360) % 360;
        fieldStrength = Math.sqrt(vx * vx + vy * vy + vz * vz);
        dipDeg = Math.toDegrees(Math.atan2(-vz, horiz));
        boolean enoughMotion = yawBinCount >= 5 && added >= 40 && solved;
        calibrated = (enoughMotion || hadPrior) && (resid2 < 0 || residualDeg < 15);
    }

    /** n·b + ΣRᵀ·c = Σm and ΣR·b + n·c = ΣR·m, with a weak pull of b toward its previous value. */
    private void solve() {
        double[][] a = new double[6][7];
        for (int i = 0; i < 3; i++) {
            a[i][i] = n + PRIOR;
            a[i + 3][i + 3] = n + 1e-6;
            for (int j = 0; j < 3; j++) { a[i][j + 3] = sR[j][i]; a[i + 3][j] = sR[i][j]; }
            a[i][6] = sM[i] + PRIOR * bias[i];
            a[i + 3][6] = sY[i];
        }
        for (int col = 0; col < 6; col++) {
            int p = col;
            for (int row = col + 1; row < 6; row++) if (Math.abs(a[row][col]) > Math.abs(a[p][col])) p = row;
            if (Math.abs(a[p][col]) < 1e-9) return;
            double[] t = a[p]; a[p] = a[col]; a[col] = t;
            for (int row = 0; row < 6; row++) {
                if (row == col) continue;
                double f = a[row][col] / a[col][col];
                for (int k = col; k < 7; k++) a[row][k] -= f * a[col][k];
            }
        }
        for (int i = 0; i < 3; i++) {
            bias[i] = (float) (a[i][6] / a[i][i]);
            c[i] = a[i + 3][6] / a[i + 3][i + 3];
        }
        solved = true;
    }
}

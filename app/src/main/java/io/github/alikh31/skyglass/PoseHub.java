package io.github.alikh31.skyglass;

/** Shared head pose. Glasses IMU wins while it streams; otherwise the phone's rotation vector is used. */
final class PoseHub {
    static final PoseHub I = new PoseHub();

    enum Source { GLASSES, PHONE, NONE }

    private final float[] phoneQ = {1, 0, 0, 0};
    private final float[] glassesRawQ = {1, 0, 0, 0};
    private float[] glassesYaw = Astro.yawQuat(0);
    private float[] glassesTrim = {1, 0, 0, 0};
    private double pitchTrimRad;
    private final float[] tmp = new float[4];
    private boolean phoneValid;
    private long glassesLastNs;
    private volatile boolean preferPhone;
    volatile String glassesModel;
    volatile float glassesVFov;
    volatile float glassesRateHz;
    volatile String glassesStatus = "not connected";
    volatile GlassesCalibration calibration;
    volatile String glassesModeInfo = "-";
    volatile String shadeInfo = "-";
    volatile String calibrationInfo = "no factory calibration";
    private float[] cameraToBody = {1, 0, 0, 0};

    synchronized void setPhone(float[] q) {
        System.arraycopy(q, 0, phoneQ, 0, 4);
        phoneValid = true;
    }

    private final float[] omega = new float[3];
    /**
     * Turning rate smoothed over EXTRA_RATE_TAU_S, used only for the extra (glasses-side) part of the
     * prediction: a steady turn gets the full lead, small fast movements are not magnified.
     */
    private final float[] omegaSlow = new float[3];
    private final float[] predicted2 = new float[4];
    static final float EXTRA_RATE_TAU_S = 0.030f;
    private final float[] predicted = new float[4];
    volatile String renderInfo = "-";
    volatile String compassInfo = "no magnetometer data";
    private boolean compassLocked;
    private double compassYawDeg;
    private long compassLastNs;
    /** Seconds over which the compass pulls the view's north; long, so that it only removes gyro drift. */
    private static final double COMPASS_TAU_S = 20;

    /**
     * northHeadingDeg: heading of magnetic north in the fusion's world frame. While automatic compass is on,
     * the view's yaw follows it: at once when it first locks, slowly afterwards.
     */
    synchronized void setCompass(boolean valid, double northHeadingDeg) {
        if (!valid || !Settings.compassAuto) { compassLocked = false; return; }
        double target = northHeadingDeg - Settings.declinationDeg;
        long now = System.nanoTime();
        if (!compassLocked) {
            compassYawDeg = target;
            compassLocked = true;
        } else {
            double dt = Math.min(0.5, (now - compassLastNs) / 1e9);
            double diff = ((target - compassYawDeg) % 360 + 540) % 360 - 180;
            compassYawDeg += diff * dt / (COMPASS_TAU_S + dt);
        }
        compassLastNs = now;
        glassesYaw = Astro.yawQuat(Math.toRadians(compassYawDeg));
    }

    /** True while the glasses' north comes from their magnetometer. */
    synchronized boolean compassLocked() { return compassLocked && Settings.compassAuto; }
    /** The connected glasses can be switched to a separate image per eye. */
    volatile boolean stereoCapable;
    /** Measured draw-to-display time of the glasses view, ms. */
    volatile float pipelineMs;
    volatile String arrivalInfo = "-";

    /** q: body-to-world; w: bias-corrected body angular rate (rad/s), used to predict the pose at display time. */
    private long glassesSampleNs;

    /** sampleNs: when the sample was measured, in System.nanoTime terms (see SampleClock). */
    synchronized void setGlasses(float[] q, float wx, float wy, float wz, long sampleNs) {
        System.arraycopy(q, 0, glassesRawQ, 0, 4);
        omega[0] = wx; omega[1] = wy; omega[2] = wz;
        glassesLastNs = System.nanoTime();
        float dt = glassesSampleNs == 0 ? 0f : (sampleNs - glassesSampleNs) / 1e9f;
        float a = dt <= 0 || dt > 0.1f ? 1f : dt / (EXTRA_RATE_TAU_S + dt);
        omegaSlow[1 - 1] += a * (wx - omegaSlow[1 - 1]);
        omegaSlow[1] += a * (wy - omegaSlow[1]);
        omegaSlow[2] += a * (wz - omegaSlow[2]);
        glassesSampleNs = sampleNs;
    }

    /** Milliseconds since the newest glasses IMU sample arrived. */
    synchronized float glassesAgeMs() {
        return glassesLastNs == 0 ? -1 : (System.nanoTime() - glassesLastNs) / 1e6f;
    }

    void setPreferPhone(boolean v) { preferPhone = v; }

    boolean preferPhone() { return preferPhone; }

    synchronized boolean glassesLive() {
        return glassesLastNs != 0 && System.nanoTime() - glassesLastNs < 500_000_000L;
    }

    synchronized Source pose(float[] out) { return pose(out, System.nanoTime()); }

    /**
     * Pose predicted for displayNs (System.nanoTime base), the moment the phone hands the frame to the
     * glasses, plus Settings.extraMs for what the glasses add before it is lit.
     */
    synchronized Source pose(float[] out, long displayNs) {
        if (!preferPhone && glassesLive()) {
            float base = Math.max(0f, Math.min((displayNs - glassesSampleNs) / 1e9f, 0.1f));
            Astro.predict(glassesRawQ, omega[1 - 1], omega[1], omega[2], base, predicted);
            Astro.predict(predicted, omegaSlow[1 - 1], omegaSlow[1], omegaSlow[2], Settings.extraMs / 1000f, predicted2);
            Astro.quatMul(predicted2, glassesTrim, tmp);
            Astro.quatMul(glassesYaw, tmp, out);
            return Source.GLASSES;
        }
        if (phoneValid) {
            System.arraycopy(phoneQ, 0, out, 0, 4);
            return Source.PHONE;
        }
        out[0] = 1; out[1] = out[2] = out[3] = 0;
        return Source.NONE;
    }

    /**
     * Aligns the glasses' yaw with a compass heading: the phone's forward heading when the phone
     * sensor is live (hold the phone pointing where you look), else north.
     */
    synchronized double recenterGlasses() {
        double target = phoneValid ? Astro.forwardHeadingDeg(phoneQ) + Settings.declinationDeg : 0;
        Astro.quatMul(glassesRawQ, glassesTrim, tmp);
        double current = Astro.forwardHeadingDeg(tmp);
        glassesYaw = Astro.yawQuat(Math.toRadians(current - target));
        return target;
    }

    /** Pitch offset (body X) between the IMU and the line of sight; the One Pro IMU may sit tilted. */
    synchronized void setPitchTrimDeg(double deg) {
        pitchTrimRad = Math.toRadians(deg);
        rebuildTrim();
    }

    synchronized double pitchTrimDeg() { return Math.toDegrees(pitchTrimRad); }

    /** Call while looking straight at the horizon: makes the current line of sight altitude 0. */
    synchronized double levelGlasses() {
        Astro.quatMul(glassesRawQ, glassesTrim, tmp);
        setPitchTrimDeg(Math.toDegrees(pitchTrimRad) - Astro.forwardAltitudeDeg(tmp));
        return pitchTrimDeg();
    }

    synchronized void setCalibration(GlassesCalibration c) {
        calibration = c;
        calibrationInfo = c.describe();
        cameraToBody = c.cameraToBody();
        rebuildTrim();
    }

    private void rebuildTrim() {
        float[] manual = {(float) Math.cos(pitchTrimRad / 2), (float) Math.sin(pitchTrimRad / 2), 0, 0};
        float[] t = new float[4];
        Astro.quatMul(cameraToBody, manual, t);
        glassesTrim = t;
    }
}

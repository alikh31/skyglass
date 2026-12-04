package io.github.alikh31.skyglass;

/**
 * The pointer: a direction in the glasses' world frame, driven by the phone. Beam mode follows the direction
 * the phone's top edge points (game rotation vector, offset so that recentring puts it at the view centre);
 * touchpad mode moves it with finger drags.
 */
final class PointerHub {
    static final PointerHub I = new PointerHub();
    static final int BEAM = 0, PAD = 1;
    static final String[] MODE_NAMES = {"Beam (aim the phone)", "Touchpad"};

    private double yaw, pitch;
    private double phoneYaw, phonePitch, yawOffset, pitchOffset;
    private final double[] smooth = new double[3];
    private long lastPhoneNs, lastMoveNs;
    private boolean phoneSeen, needRecenter = true;
    private volatile boolean pressed;

    boolean pressed() { return pressed; }

    /** Phone orientation (w, x, y, z), body to a gravity-aligned world with arbitrary heading. */
    private boolean absolute;

    /**
     * absolute: q comes from the phone's compass-referenced rotation vector, so the beam goes where the phone
     * really points (the glasses' frame is north-aligned too). Otherwise q has an arbitrary heading and the
     * beam is relative to the last recentre.
     */
    synchronized void phone(float[] q, long timeNs, boolean absolute) {
        if (absolute != this.absolute) {
            this.absolute = absolute;
            needRecenter = true;
            lastPhoneNs = 0;
        }
        float[] r = new float[9];
        Astro.quatToRows(q, r);
        double a = lastPhoneNs == 0 ? 1 : Math.min(1, (timeNs - lastPhoneNs) / 1e9 / 0.04);
        lastPhoneNs = timeNs;
        double[] top = {r[1], r[4], r[7]};
        for (int i = 0; i < 3; i++) smooth[i] += a * (top[i] - smooth[i]);
        phoneYaw = Math.toDegrees(Math.atan2(smooth[0], smooth[1]));
        phonePitch = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, smooth[2] / Math.max(1e-6, norm(smooth))))));
        phoneSeen = true;
        if (Settings.pointerMode != BEAM) return;
        if (needRecenter) {
            if (absolute) { yawOffset = Settings.declinationDeg; pitchOffset = 0; needRecenter = false; }
            else recenterToHead();
        }
        yaw = wrap(phoneYaw + yawOffset);
        pitch = clampPitch(phonePitch + pitchOffset);
        moved(timeNs);
    }

    /** Touchpad drag in pixels. */
    synchronized void drag(float dxPx, float dyPx) {
        if (Settings.pointerMode != PAD) return;
        if (needRecenter) recenterToHead();
        double k = Settings.padDegPerPx;
        yaw = wrap(yaw + dxPx * k);
        pitch = clampPitch(pitch - dyPx * k);
        moved(System.nanoTime());
    }

    private void moved(long nowNs) {
        if (nowNs - lastMoveNs < 33_000_000L) return;
        lastMoveNs = nowNs;
        Source s = SourceHub.I.current();
        if (s != null) s.onPointer(Source.MOVE, yaw, pitch, pressed);
    }

    void press(boolean down) {
        double y, p;
        synchronized (this) { pressed = down; y = yaw; p = pitch; }
        Source s = SourceHub.I.current();
        if (s != null) s.onPointer(down ? Source.DOWN : Source.UP, y, p, down);
    }

    void click() {
        double y, p;
        synchronized (this) { y = yaw; p = pitch; }
        Source s = SourceHub.I.current();
        if (s != null) s.onPointer(Source.CLICK, y, p, false);
    }

    /** Aligns the pointer again on the next phone sample: by compass when available, else to the view centre. */
    synchronized void autoAlign() { needRecenter = true; }

    /** Puts the pointer at the centre of the view. */
    synchronized void recenterToHead() {
        float[] q = new float[4];
        PoseHub.I.pose(q);
        double headYaw = Astro.forwardHeadingDeg(q), headPitch = Astro.forwardAltitudeDeg(q);
        if (Settings.pointerMode == BEAM && !phoneSeen) { needRecenter = true; return; }
        yawOffset = headYaw - phoneYaw;
        pitchOffset = headPitch - phonePitch;
        yaw = wrap(headYaw);
        pitch = clampPitch(headPitch);
        needRecenter = false;
    }

    synchronized double yawDeg() { return yaw; }

    synchronized double pitchDeg() { return pitch; }

    /** Unit direction in the world frame (x east, y north, z up). */
    synchronized void direction(float[] out) {
        double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
        out[0] = (float) (Math.cos(p) * Math.sin(y));
        out[1] = (float) (Math.cos(p) * Math.cos(y));
        out[2] = (float) Math.sin(p);
    }

    private static double norm(double[] v) { return Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); }

    static double wrap(double deg) { return ((deg % 360) + 360) % 360; }

    private static double clampPitch(double p) { return Math.max(-89, Math.min(89, p)); }
}

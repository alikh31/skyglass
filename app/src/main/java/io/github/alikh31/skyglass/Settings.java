package io.github.alikh31.skyglass;

import android.content.SharedPreferences;

/** User settings, kept in SharedPreferences. */
final class Settings {
    private Settings() {}

    static final double DEFAULT_LAT = 50.11, DEFAULT_LON = 8.68;

    static volatile boolean lines = true, labels = true, grid = true;
    static volatile float glassesFovScale = 1f;
    /** Lens tint of the One / One Pro: 0 light, 1 medium, 2 dark. Dark = most immersive. */
    static volatile int shade = 2;
    /**
     * Prediction beyond the phone's own (measured) draw-to-display time: what the cable and the glasses add
     * before the frame is lit, ms.
     */
    static volatile int extraMs = 8;
    /** A refresh is targeted only if its submission deadline is at least this far away, microseconds. */
    static volatile int marginUs = 3500;
    /** Multisampling of the glasses view (0 or 4). */
    static volatile int msaa = 4;
    /** How long before its refresh a frame is stamped as due, microseconds. */
    static volatile int stampUs = 4167;
    /** Frame targeting: 0 preferred refresh, 1 earliest reachable (skip if drawn), 2 earliest reachable (always draw). */
    static volatile int policy = 1;
    /** PointerHub.BEAM or PointerHub.PAD. */
    static volatile int pointerMode = PointerHub.BEAM;
    /** Touchpad speed, degrees of pointer travel per pixel of finger travel. */
    static volatile float padDegPerPx = 0.05f;
    static volatile boolean pointerVisible = true;
    /** Show a thumbstick and buttons on the controller page instead of the tap pad. */
    static volatile boolean gamepadUi = false;
    /**
     * Viewport streams: how far the head may turn inside the streamed picture before the source is asked to
     * re-aim, as a percentage of the spare angle around the glasses' view. 0 = re-aim on every movement.
     */
    static volatile int aimZonePct = 60;
    /** How much wider than the glasses' view a remote picture should be, percent; 0 = worked out from zone and latency. */
    static volatile int streamMarginPct = 0;
    /** How often the head pose goes to the source while inside a zone: 0 slow, 1 medium, 2 fast. */
    static volatile int aimRate = 0;
    /** The hand that holds the phone; the beam starts on that side. */
    static volatile boolean leftHand;
    /** Development: decode every viewport frame on the network thread (the old behaviour) to compare latency. */
    static volatile boolean decodeInline;
    /**
     * 3D output. HALF_SBS: both eyes side by side, squeezed, in the normal 1920x1080 picture; the glasses must be
     * in their "3D Mode: Half SBS". FULL_SBS: the app switches the glasses to 3840x1080 for stereo sources (the
     * phone must be able to output that). Not saved: the glasses leave 3D mode when reconnected.
     */
    static final int STEREO_OFF = 0, STEREO_HALF_SBS = 1, STEREO_FULL_SBS = 2;
    static final String[] STEREO_NAMES = {"Off", "Half SBS", "Full SBS"};
    static volatile int stereoOutput = STEREO_OFF;
    /** Show the glasses view as an activity on the glasses display, not as a presentation. */
    static volatile boolean outputAsActivity;
    /** Kalman head smoothing: 0 off, 1 light, 2 strong (HeadSmoother.PRESETS). */
    static volatile int smooth = 0;
    /** Keep north aligned from the glasses' magnetometer, and aim the phone beam by the phone's compass. */
    static volatile boolean compassAuto = true;
    /** Magnetometer offset of the glasses learned so far (MagCompass), kept between sessions. */
    static final float[] magBias = new float[3];
    static volatile boolean magBiasValid;
    /** Magnetic declination at the observer (east positive), and the field expected there, from the world model. */
    static volatile float declinationDeg, expectedDipDeg, expectedFieldUt;
    static volatile double lat = DEFAULT_LAT, lon = DEFAULT_LON;
    static volatile String locationSource = "default (Frankfurt)";

    static void load(SharedPreferences p) {
        lines = p.getBoolean("lines", true);
        labels = p.getBoolean("labels", true);
        grid = p.getBoolean("grid", true);
        shade = Math.max(0, Math.min(2, p.getInt("shade", 2)));
        extraMs = Math.max(0, Math.min(60, p.getInt("extraMs", 8)));
        smooth = Math.max(0, Math.min(2, p.getInt("smooth", 0)));
        pointerMode = p.getInt("pointerMode", PointerHub.BEAM) == PointerHub.PAD ? PointerHub.PAD : PointerHub.BEAM;
        padDegPerPx = Math.max(0.01f, Math.min(0.2f, p.getFloat("padDegPerPx", 0.05f)));
        pointerVisible = p.getBoolean("pointerVisible", true);
        gamepadUi = p.getBoolean("gamepadUi", false);
        aimZonePct = Math.max(0, Math.min(90, p.getInt("aimZonePct", 60)));
        streamMarginPct = Math.max(0, Math.min(100, p.getInt("streamMarginPct", 0)));
        aimRate = Math.max(0, Math.min(2, p.getInt("aimRate", 0)));
        leftHand = p.getBoolean("leftHand", false);
        outputAsActivity = p.getBoolean("outputAsActivity", false);
        compassAuto = p.getBoolean("compassAuto", true);
        magBiasValid = p.getBoolean("magBiasValid", false);
        for (int i = 0; i < 3; i++) magBias[i] = p.getFloat("magBias" + i, 0f);
        glassesFovScale = p.getFloat("fovScale", 1f);
        PoseHub.I.setPreferPhone(p.getBoolean("preferPhone", false));
        PoseHub.I.setPitchTrimDeg(p.getFloat("pitchTrimCal", 0f));
        if (p.contains("lat")) {
            lat = p.getFloat("lat", (float) DEFAULT_LAT);
            lon = p.getFloat("lon", (float) DEFAULT_LON);
            locationSource = "last fix";
        }
    }

    static void save(SharedPreferences p) {
        SharedPreferences.Editor e = p.edit()
                .putBoolean("lines", lines).putBoolean("labels", labels).putBoolean("grid", grid).putInt("shade", shade).putInt("extraMs", extraMs).putInt("smooth", smooth)
                .putInt("pointerMode", pointerMode).putFloat("padDegPerPx", padDegPerPx).putBoolean("pointerVisible", pointerVisible).putBoolean("gamepadUi", gamepadUi).putInt("aimZonePct", aimZonePct).putInt("streamMarginPct", streamMarginPct).putInt("aimRate", aimRate).putBoolean("leftHand", leftHand)
                .putBoolean("outputAsActivity", outputAsActivity)
                .putBoolean("compassAuto", compassAuto).putBoolean("magBiasValid", magBiasValid)
                .putFloat("magBias0", magBias[0]).putFloat("magBias1", magBias[1]).putFloat("magBias2", magBias[2])
                .putFloat("fovScale", glassesFovScale).putBoolean("preferPhone", PoseHub.I.preferPhone())
                .putFloat("pitchTrimCal", (float) PoseHub.I.pitchTrimDeg());
        if (!locationSource.startsWith("default")) e.putFloat("lat", (float) lat).putFloat("lon", (float) lon);
        e.apply();
    }
}

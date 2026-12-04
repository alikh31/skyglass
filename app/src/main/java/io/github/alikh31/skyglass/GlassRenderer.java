package io.github.alikh31.skyglass;

import android.opengl.GLES20;
import android.opengl.Matrix;

/** Draws the glasses view: the selected source, its status text, and the pointer. */
final class GlassRenderer {
    private static final float[] STATUS_COLOR = {0.75f, 0.85f, 1f, 0.9f}, HOVER_COLOR = {1f, 0.95f, 0.75f, 1f};
    private static volatile int lastW = 1920, lastH = 1080;
    private static volatile float lastHz = 120f;

    private final Frame f = new Frame();
    private final float[] q = new float[4];
    private final PointerLayer pointer = new PointerLayer();
    private final TextSprite statusText = new TextSprite(), hoverText = new TextSprite();
    private Source inited;

    /** width, height, horizontal and vertical field of view (degrees), refresh rate of the glasses view. */
    static float[] display() {
        GlassesCalibration cal = PoseHub.I.calibration;
        float fovV = cal != null ? (float) cal.verticalFovDeg() : PoseHub.I.glassesVFov > 0 ? PoseHub.I.glassesVFov : 27f;
        float fovH = cal != null ? (float) cal.horizontalFovDeg()
                : (float) Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(fovV / 2)) * lastW / lastH));
        // Picture size changes how much of the content the display covers: report the angles actually shown.
        float k = Settings.glassesFovScale;
        fovH = (float) Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(fovH / 2)) * k));
        fovV = (float) Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(fovV / 2)) * k));
        return new float[] {lastW, lastH, fovH, fovV, lastHz};
    }

    /** A new GL context: everything created in the old one is gone. */
    void onContextCreated(float refreshHz) {
        lastHz = refreshHz;
        inited = null;
        pointer.init();
        statusText.init();
        hoverText.init();
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_BLEND);
    }

    private int surfW = 1920, surfH = 1080;
    private final float[] qEye = new float[4];

    void onSurfaceChanged(int w, int h) {
        surfW = w;
        surfH = h;
        lastW = w >= h * 3 ? w / 2 : w;
        lastH = h;
    }

    /** Side-by-side display: the left half of the surface goes to the left eye, the right half to the right. */
    private boolean stereo() { return surfW >= surfH * 3 || Settings.stereoOutput == Settings.STEREO_HALF_SBS; }

    /** Draws the view as it should look at displayNs (System.nanoTime base), the moment the frame is shown. */
    void drawFrame(long displayNs) {
        PoseHub hub = PoseHub.I;
        hub.pose(q, displayNs);
        Source s = SourceHub.I.current();
        if (s != inited) {
            if (inited != null) inited.release();
            if (s != null) s.init();
            inited = s;
        }
        GLES20.glViewport(0, 0, surfW, surfH);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (s == null) return;
        boolean stereo = stereo();
        int vw = stereo ? surfW / 2 : surfW;
        GlassesCalibration cal = hub.calibration;
        Astro.equatorialToEnu(Astro.localSiderealDeg(System.currentTimeMillis(), Settings.lon), Settings.lat, f.eqToWorld);
        for (int e = 0; e < (stereo ? 2 : 1); e++) {
            int eye = stereo ? e : -1;
            GLES20.glViewport(e * vw, 0, vw, surfH);
            f.width = vw;
            f.height = surfH;
            f.pxScale = surfH / 1080f;
            f.eye = eye;
            if (cal != null && eye >= 0) Astro.quatMul(q, cal.eyeDelta(eye), qEye);
            else System.arraycopy(q, 0, qEye, 0, 4);
            Astro.viewFromQuat(qEye, f.view);
            if (cal != null) {
                cal.projection(f.proj, vw, surfH, 0.1f, 10f, eye);
                f.proj[0] /= Settings.glassesFovScale;
                f.proj[5] /= Settings.glassesFovScale;
            } else {
                float vfov = (hub.glassesVFov > 0 ? hub.glassesVFov : 23.5f) * Settings.glassesFovScale;
                Matrix.perspectiveM(f.proj, 0, vfov, vw / (float) Math.max(1, surfH), 0.1f, 10f);
            }
            Matrix.multiplyMM(f.worldMvp, 0, f.proj, 0, f.view, 0);
            Matrix.multiplyMM(f.skyMvp, 0, f.worldMvp, 0, f.eqToWorld, 0);
            s.draw(f);
            statusText.draw(s.status(), 0f, -0.35f, 0.5f, 44f, STATUS_COLOR, f);
            if (Settings.pointerVisible) {
                pointer.draw(f);
                if (pointer.inView) hoverText.draw(s.hover(), pointer.ndcX + 0.035f, pointer.ndcY + 0.06f, 0f, 40f, HOVER_COLOR, f);
            }
        }
    }
}

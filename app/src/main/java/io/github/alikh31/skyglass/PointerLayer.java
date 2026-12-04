package io.github.alikh31.skyglass;

import android.opengl.GLES20;
import android.opengl.Matrix;

import java.nio.FloatBuffer;

/** The pointer on the glasses: a ring where the phone points, a beam from the hand towards it, a dim marker at the edge when it is out of view. */
final class PointerLayer {
    private static final String VS =
            "attribute vec2 aPos; attribute vec3 aC; varying vec3 vC; void main(){ gl_Position = vec4(aPos,0.0,1.0); vC = aC; }\n";
    private static final String FS =
            "precision mediump float; uniform vec4 uCol; uniform float uMode; varying vec3 vC;\n" +
            "void main(){ float a;\n" +
            "  if (uMode < 0.5) { float d = length(vC.xy);\n" +
            "    float ring = 1.0 - smoothstep(0.07, 0.14, abs(d - 0.78));\n" +
            "    float dot = 1.0 - smoothstep(0.10, 0.18, d);\n" +
            "    float fill = (1.0 - smoothstep(0.70, 0.78, d)) * vC.z;\n" +
            "    a = max(max(ring, dot), fill * 0.55);\n" +
            "  } else { a = vC.z * (1.0 - smoothstep(0.4, 1.0, abs(vC.x))); }\n" +
            "  gl_FragColor = vec4(uCol.rgb * uCol.a * a, 1.0); }\n";

    private int prog;
    private final FloatBuffer buf = Gl.floats(new float[20]);
    private final float[] dir = new float[4], clip = new float[4], eye = new float[4];
    /** Where the pointer was drawn, NDC; used to place the hover text. */
    float ndcX, ndcY;
    boolean inView;

    void init() { prog = Gl.program(VS, FS); }

    void release() { GLES20.glDeleteProgram(prog); }

    void draw(Frame f) {
        PointerHub hub = PointerHub.I;
        hub.direction(dir);
        dir[3] = 1f;
        Matrix.multiplyMV(clip, 0, f.worldMvp, 0, dir, 0);
        Matrix.multiplyMV(eye, 0, f.view, 0, dir, 0);
        inView = clip[3] > 1e-4f && Math.abs(clip[0] / clip[3]) < 0.97f && Math.abs(clip[1] / clip[3]) < 0.95f;
        if (inView) {
            ndcX = clip[0] / clip[3];
            ndcY = clip[1] / clip[3];
        } else {
            double ang = Math.atan2(eye[1], eye[0]);
            if (Math.hypot(eye[0], eye[1]) < 1e-5) ang = Math.PI / 2;
            double cx = Math.cos(ang), cy = Math.sin(ang);
            double k = Math.min(0.94 / Math.max(1e-6, Math.abs(cx)), 0.90 / Math.max(1e-6, Math.abs(cy)));
            ndcX = (float) (cx * k);
            ndcY = (float) (cy * k);
        }
        boolean pressed = hub.pressed();
        float s = Math.max(0.6f, f.pxScale);
        GLES20.glUseProgram(prog);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        int uCol = GLES20.glGetUniformLocation(prog, "uCol"), uMode = GLES20.glGetUniformLocation(prog, "uMode");

        if (Settings.pointerMode == PointerHub.BEAM) drawBeam(f, pressed, s, uCol, uMode);

        float r = (inView ? (pressed ? 20f : 24f) : 13f) * s, rx = r * 2f / f.width, ry = r * 2f / f.height, fill = pressed ? 1f : 0f;
        put(new float[] {ndcX - rx, ndcY - ry, -1, -1, fill, ndcX + rx, ndcY - ry, 1, -1, fill,
                         ndcX - rx, ndcY + ry, -1, 1, fill, ndcX + rx, ndcY + ry, 1, 1, fill});
        GLES20.glUniform1f(uMode, 0f);
        if (inView) GLES20.glUniform4f(uCol, 0.35f, 0.85f, 1f, 1f);
        else GLES20.glUniform4f(uCol, 0.35f, 0.85f, 1f, 0.45f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private final float[] hand = new float[3], p4 = new float[4], e4 = new float[4], c4 = new float[4];
    private final float[] sx = new float[ArmModel.SAMPLES + 1], sy = new float[ArmModel.SAMPLES + 1], sw = new float[ArmModel.SAMPLES + 1];
    private final float[] strip = new float[(ArmModel.SAMPLES + 1) * 10];
    private final FloatBuffer stripBuf = Gl.floats(new float[(ArmModel.SAMPLES + 1) * 10]);
    private double torsoHeading = Double.NaN;
    private long torsoNs;

    /**
     * The beam as a ray in space: it starts at the hand that holds the phone (ArmModel), runs along the phone's
     * direction and meets the ring far away, so it enters the view from the side of that hand. With one image per
     * eye the ray is shifted by half the eye distance, which gives it real depth.
     */
    private void drawBeam(Frame f, boolean pressed, float s, int uCol, int uMode) {
        double headHeading = Math.toDegrees(Math.atan2(-f.view[2], -f.view[6]));
        long now = System.nanoTime();
        double dt = torsoNs == 0 ? 0 : Math.min(0.2, (now - torsoNs) / 1e9);
        torsoNs = now;
        // The body turns later and less than the head: follow the head's heading over about a second.
        torsoHeading = Double.isNaN(torsoHeading) ? headHeading : ArmModel.approachHeading(torsoHeading, headHeading, dt / (1.0 + dt));
        ArmModel.hand(torsoHeading, dir, Settings.leftHand, hand);
        float eyeShift = f.eye < 0 ? 0f : (f.eye == 0 ? 0.5f : -0.5f) * ArmModel.IPD;

        int n = 0;
        for (int i = 0; i < ArmModel.SAMPLES; i++) {
            float t = ArmModel.sampleDistance(i);
            p4[0] = hand[0] + dir[0] * t; p4[1] = hand[1] + dir[1] * t; p4[2] = hand[2] + dir[2] * t; p4[3] = 1f;
            Matrix.multiplyMV(e4, 0, f.view, 0, p4, 0);
            e4[0] += eyeShift;
            Matrix.multiplyMV(c4, 0, f.proj, 0, e4, 0);
            if (c4[3] < 0.12f) { if (n > 0) break; continue; }
            sx[n] = c4[0] / c4[3]; sy[n] = c4[1] / c4[3]; sw[n] = c4[3];
            n++;
        }
        if (inView && n > 0) { sx[n] = ndcX; sy[n] = ndcY; sw[n] = 1e4f; n++; }
        if (n < 2) return;
        for (int i = 0; i < n; i++) {
            int a = Math.max(0, i - 1), b = Math.min(n - 1, i + 1);
            float dx = (sx[b] - sx[a]) * f.width, dy = (sy[b] - sy[a]) * f.height;
            float len = (float) Math.hypot(dx, dy);
            if (len < 1e-6f) { dx = 1; dy = 0; len = 1; }
            // About 1 cm wide at arm's length, never thinner than a hairline.
            float half = Math.max(1.6f, Math.min(16f, 5f / sw[i])) * s;
            float nx = -dy / len * half * 2f / f.width, ny = dx / len * half * 2f / f.height;
            float alpha = Math.max(0.22f, Math.min(0.8f, 0.45f / sw[i] + 0.2f));
            int o = i * 10;
            strip[o] = sx[i] - nx; strip[o + 1] = sy[i] - ny; strip[o + 2] = -1; strip[o + 3] = 0; strip[o + 4] = alpha;
            strip[o + 5] = sx[i] + nx; strip[o + 6] = sy[i] + ny; strip[o + 7] = 1; strip[o + 8] = 0; strip[o + 9] = alpha;
        }
        stripBuf.position(0);
        stripBuf.put(strip, 0, n * 10).position(0);
        int aPos = GLES20.glGetAttribLocation(prog, "aPos"), aC = GLES20.glGetAttribLocation(prog, "aC");
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 20, stripBuf);
        stripBuf.position(2);
        GLES20.glEnableVertexAttribArray(aC);
        GLES20.glVertexAttribPointer(aC, 3, GLES20.GL_FLOAT, false, 20, stripBuf);
        stripBuf.position(0);
        GLES20.glUniform1f(uMode, 1f);
        GLES20.glUniform4f(uCol, 0.25f, 0.75f, 1f, pressed ? 1f : 0.6f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, n * 2);
    }

    private void put(float[] v) {
        buf.position(0);
        buf.put(v).position(0);
        int aPos = GLES20.glGetAttribLocation(prog, "aPos"), aC = GLES20.glGetAttribLocation(prog, "aC");
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 20, buf);
        buf.position(2);
        GLES20.glEnableVertexAttribArray(aC);
        GLES20.glVertexAttribPointer(aC, 3, GLES20.GL_FLOAT, false, 20, buf);
        buf.position(0);
    }
}

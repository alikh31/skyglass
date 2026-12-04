package io.github.alikh31.skyglass;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/** An equirectangular panorama (full or partial sphere) fixed in the world, centred at a heading. */
final class PanoSource {
    private static final String VS =
            "uniform mat4 uMvp; uniform vec2 uFov; uniform float uYaw; uniform vec4 uTex;\n" +
            "attribute vec2 aUv; varying vec2 vUv;\n" +
            "void main(){ float lon = (aUv.x - 0.5) * uFov.x + uYaw; float lat = (0.5 - aUv.y) * uFov.y;\n" +
            "  vec3 d = vec3(cos(lat) * sin(lon), cos(lat) * cos(lon), sin(lat));\n" +
            "  gl_Position = uMvp * vec4(d, 1.0); vUv = aUv * uTex.xy + uTex.zw; }\n";
    private static final String FS =
            "precision mediump float; uniform sampler2D uTex0; varying vec2 vUv;\n" +
            "void main(){ gl_FragColor = vec4(texture2D(uTex0, vUv).rgb, 1.0); }\n";
    private static final int NX = 96, NY = 48;

    /** Largest texture side the GPU accepts; images are decoded no larger than this. */
    static volatile int maxTextureSize = 4096;

    private int prog, vbo, ibo, tex;
    private boolean inited, hasTexture;
    /** pending: waiting for upload. current: what the texture holds, kept to re-upload after a GL context loss. */
    private Bitmap pending, current;
    private SourceProtocol.Pano header, pendingHeader;
    private double yaw0;
    /** False until the first image has been given a heading (a first image with yaw "keep" is placed at the view). */
    private boolean placed;

    synchronized void setImage(Bitmap bmp, SourceProtocol.Pano h, double viewHeadingDeg) {
        if (pending != null && pending != current) pending.recycle();
        pending = bmp;
        pendingHeader = h;
        if (h.yawMode == SourceProtocol.Pano.YAW_ABSOLUTE) yaw0 = h.yawDeg;
        else if (h.yawMode == SourceProtocol.Pano.YAW_VIEW || !placed) yaw0 = viewHeadingDeg;
        placed = true;
    }

    synchronized void clear() {
        if (pending != null && pending != current) pending.recycle();
        if (current != null) current.recycle();
        current = null;
        pending = null;
        pendingHeader = null;
        header = null;
        hasTexture = false;
        placed = false;
    }

    synchronized boolean hasImage() { return hasTexture || pending != null; }

    synchronized boolean stereo() {
        SourceProtocol.Pano h = pendingHeader != null ? pendingHeader : header;
        return h != null && !h.stereo.equals("mono");
    }

    synchronized void recenter(double headingDeg) { yaw0 = headingDeg; }

    /** Texture coordinates under a direction, or null. */
    synchronized double[] uv(double headingDeg, double altDeg) {
        SourceProtocol.Pano h = pendingHeader != null ? pendingHeader : header;
        return h == null ? null : h.uv(headingDeg, altDeg, yaw0);
    }

    void init() {
        prog = Gl.program(VS, FS);
        float[] v = new float[(NX + 1) * (NY + 1) * 2];
        for (int y = 0, i = 0; y <= NY; y++)
            for (int x = 0; x <= NX; x++) { v[i++] = x / (float) NX; v[i++] = y / (float) NY; }
        vbo = Gl.vbo(v);
        short[] idx = new short[NX * NY * 6];
        for (int y = 0, i = 0; y < NY; y++)
            for (int x = 0; x < NX; x++) {
                int a = y * (NX + 1) + x, b = a + 1, c = a + NX + 1, d = c + 1;
                idx[i++] = (short) a; idx[i++] = (short) c; idx[i++] = (short) b;
                idx[i++] = (short) b; idx[i++] = (short) c; idx[i++] = (short) d;
            }
        ShortBuffer sb = ByteBuffer.allocateDirect(idx.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        sb.put(idx).position(0);
        int[] id = new int[1];
        GLES20.glGenBuffers(1, id, 0);
        ibo = id[0];
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo);
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idx.length * 2, sb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        GLES20.glGenTextures(1, id, 0);
        tex = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        int[] max = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0);
        if (max[0] > 0) maxTextureSize = Math.min(max[0], 8192);
        inited = true;
        synchronized (this) {
            hasTexture = false;
            if (pending == null) pending = current;
        }
    }

    void release() {
        if (!inited) return;
        GLES20.glDeleteTextures(1, new int[] {tex}, 0);
        GLES20.glDeleteBuffers(2, new int[] {vbo, ibo}, 0);
        GLES20.glDeleteProgram(prog);
        inited = false;
        synchronized (this) { hasTexture = false; }
    }

    void draw(Frame f) {
        SourceProtocol.Pano h;
        double yaw;
        synchronized (this) {
            if (pending != null) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, pending, 0);
                if (current != null && current != pending) current.recycle();
                current = pending;
                pending = null;
                if (pendingHeader != null) header = pendingHeader;
                pendingHeader = null;
                hasTexture = true;
            }
            if (!hasTexture || header == null) return;
            h = header;
            yaw = yaw0;
        }
        GLES20.glUseProgram(prog);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, f.worldMvp, 0);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uFov"), (float) Math.toRadians(h.fovH), (float) Math.toRadians(h.fovV));
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uYaw"), (float) Math.toRadians(yaw));
        // Each eye gets its half of a stereo image; a mono display shows the left eye's.
        int uTex = GLES20.glGetUniformLocation(prog, "uTex");
        if (h.stereo.equals("top-bottom")) GLES20.glUniform4f(uTex, 1f, 0.5f, 0f, f.eye == 1 ? 0.5f : 0f);
        else if (h.stereo.equals("left-right")) GLES20.glUniform4f(uTex, 0.5f, 1f, f.eye == 1 ? 0.5f : 0f, 0f);
        else GLES20.glUniform4f(uTex, 1f, 1f, 0f, 0f);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex0"), 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        Gl.attrib(prog, "aUv", 2, 2, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, NX * NY * 6, GLES20.GL_UNSIGNED_SHORT, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnable(GLES20.GL_BLEND);
    }
}

package io.github.alikh31.skyglass;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.nio.FloatBuffer;

/**
 * A frame the source rendered for one head pose (rectilinear, wider than the glasses' view), kept fixed in the
 * world at that pose. The head moves over it freely until the next frame arrives, so head tracking never
 * waits for the network.
 */
final class ViewportLayer {
    private static final String VS =
            "uniform mat4 uMvp; uniform vec3 uRight; uniform vec3 uUp; uniform vec3 uFwd; uniform vec4 uTex;\n" +
            "attribute vec2 aXY; varying vec2 vUv;\n" +
            "void main(){ gl_Position = uMvp * vec4(uFwd + aXY.x * uRight + aXY.y * uUp, 1.0);\n" +
            "  vUv = vec2(aXY.x * 0.5 + 0.5, 0.5 - aXY.y * 0.5) * uTex.xy + uTex.zw; }\n";
    private static final String FS =
            "precision mediump float; uniform sampler2D uTex0; varying vec2 vUv;\n" +
            "void main(){ gl_FragColor = vec4(texture2D(uTex0, vUv).rgb, 1.0); }\n";
    private static final String VS_VIDEO =
            "uniform mat4 uMvp; uniform vec3 uRight; uniform vec3 uUp; uniform vec3 uFwd; uniform vec4 uTex; uniform mat4 uSt;\n" +
            "attribute vec2 aXY; varying vec2 vUv;\n" +
            "void main(){ gl_Position = uMvp * vec4(uFwd + aXY.x * uRight + aXY.y * uUp, 1.0);\n" +
            "  vec2 uv = vec2(aXY.x * 0.5 + 0.5, 0.5 - aXY.y * 0.5) * uTex.xy + uTex.zw;\n" +
            "  vUv = (uSt * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy; }\n";
    private static final String FS_VIDEO =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; uniform samplerExternalOES uTex0; varying vec2 vUv;\n" +
            "void main(){ gl_FragColor = vec4(texture2D(uTex0, vUv).rgb, 1.0); }\n";
    private static final int OES = 0x8D65;

    /** Decodes video frames into this layer's texture; set before init(). */
    VideoDecoder video;
    private int videoProg, videoTex;
    private android.graphics.SurfaceTexture surfaceTexture;
    private android.view.Surface surface;
    private SourceProtocol.ViewFrame videoHeader;
    private final float[] st = new float[16];
    /** Phone-clock time (ms) of the pose of the video frame on screen, 0 if none; and how many were shown. */
    volatile long shownPoseTimeMs;
    volatile int shownFrames;

    private int prog, tex;
    private boolean inited, hasTexture;
    private Bitmap pending;
    private SourceProtocol.ViewFrame pendingHeader, header;
    private final FloatBuffer quad = Gl.floats(new float[] {-1, -1, 1, -1, -1, 1, 1, 1});
    private final float[] rows = new float[9];

    synchronized void setFrame(Bitmap bmp, SourceProtocol.ViewFrame h) {
        if (pending != null) pending.recycle();
        pending = bmp;
        pendingHeader = h;
    }

    synchronized void clear() {
        if (pending != null) pending.recycle();
        pending = null;
        pendingHeader = null;
        header = null;
        hasTexture = false;
    }

    synchronized boolean hasFrame() { return hasTexture || pending != null || videoHeader != null; }

    void init() {
        prog = Gl.program(VS, FS);
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        tex = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        if (video != null) {
            videoProg = Gl.program(VS_VIDEO, FS_VIDEO);
            newVideoSurface();
        }
        inited = true;
        synchronized (this) { hasTexture = false; }
    }

    private void newVideoSurface() {
        if (surfaceTexture != null) {
            video.setSurface(null);
            surface.release();
            surfaceTexture.release();
            GLES20.glDeleteTextures(1, new int[] {videoTex}, 0);
        }
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        videoTex = id[0];
        GLES20.glBindTexture(OES, videoTex);
        GLES20.glTexParameteri(OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        surfaceTexture = new android.graphics.SurfaceTexture(videoTex);
        surface = new android.view.Surface(surfaceTexture);
        videoHeader = null;
        video.setSurface(surface);
    }

    void release() {
        if (!inited) return;
        if (surfaceTexture != null) {
            if (video != null) video.setSurface(null);
            surface.release();
            surfaceTexture.release();
            surfaceTexture = null;
            GLES20.glDeleteTextures(1, new int[] {videoTex}, 0);
            GLES20.glDeleteProgram(videoProg);
        }
        GLES20.glDeleteTextures(1, new int[] {tex}, 0);
        GLES20.glDeleteProgram(prog);
        inited = false;
        synchronized (this) { hasTexture = false; }
    }

    void draw(Frame f) {
        SourceProtocol.ViewFrame h;
        boolean isVideo = false;
        if (surfaceTexture != null && f.eye != 1) {
            // One update per frame (before the left or only eye), so both eyes show the same picture.
            try {
                surfaceTexture.updateTexImage();
            } catch (RuntimeException e) {
                // The texture's buffers are gone (seen when the glasses display reconnects): start a fresh one.
                android.util.Log.w("SkyGlass/Video", "video texture lost, recreating: " + e.getMessage());
                newVideoSurface();
                return;
            }
            SourceProtocol.ViewFrame vh = video.header(surfaceTexture.getTimestamp());
            if (vh != null && vh != videoHeader) {
                videoHeader = vh;
                shownPoseTimeMs = vh.t;
                shownFrames++;
            }
            surfaceTexture.getTransformMatrix(st);
        }
        synchronized (this) {
            if (pending != null) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, pending, 0);
                pending.recycle();
                pending = null;
                header = pendingHeader;
                hasTexture = true;
                videoHeader = null;
            }
            if (videoHeader != null) { h = videoHeader; isVideo = true; }
            else if (hasTexture && header != null) h = header;
            else return;
        }
        Astro.quatToRows(h.q, rows);
        float tx = (float) Math.tan(Math.toRadians(h.fovH / 2)), ty = (float) Math.tan(Math.toRadians(h.fovV / 2));
        int p = isVideo ? videoProg : prog;
        GLES20.glUseProgram(p);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uMvp"), 1, false, f.worldMvp, 0);
        GLES20.glUniform3f(GLES20.glGetUniformLocation(p, "uRight"), rows[0] * tx, rows[3] * tx, rows[6] * tx);
        GLES20.glUniform3f(GLES20.glGetUniformLocation(p, "uUp"), rows[1] * ty, rows[4] * ty, rows[7] * ty);
        GLES20.glUniform3f(GLES20.glGetUniformLocation(p, "uFwd"), -rows[2], -rows[5], -rows[8]);
        int uTex = GLES20.glGetUniformLocation(p, "uTex");
        if (h.stereo.equals("left-right")) GLES20.glUniform4f(uTex, 0.5f, 1f, f.eye == 1 ? 0.5f : 0f, 0f);
        else if (h.stereo.equals("top-bottom")) GLES20.glUniform4f(uTex, 1f, 0.5f, 0f, f.eye == 1 ? 0.5f : 0f);
        else GLES20.glUniform4f(uTex, 1f, 1f, 0f, 0f);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        if (isVideo) {
            GLES20.glBindTexture(OES, videoTex);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uSt"), 1, false, st, 0);
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTex0"), 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        int aXY = GLES20.glGetAttribLocation(p, "aXY");
        GLES20.glEnableVertexAttribArray(aXY);
        quad.position(0);
        GLES20.glVertexAttribPointer(aXY, 2, GLES20.GL_FLOAT, false, 8, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glEnable(GLES20.GL_BLEND);
    }
}

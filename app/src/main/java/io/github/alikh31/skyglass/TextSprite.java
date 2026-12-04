package io.github.alikh31.skyglass;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.nio.FloatBuffer;

/** One line of text drawn at a screen position; the texture is rebuilt only when the text changes. */
final class TextSprite {
    private static final String VS =
            "attribute vec2 aPos; attribute vec2 aUv; varying vec2 vUv; void main(){ gl_Position = vec4(aPos,0.0,1.0); vUv = aUv; }\n";
    private static final String FS =
            "precision mediump float; uniform sampler2D uTex; uniform vec4 uCol; varying vec2 vUv;\n" +
            "void main(){ float a = texture2D(uTex, vUv).a * uCol.a; gl_FragColor = vec4(uCol.rgb * a, a); }\n";
    private static final int TEX_W = 1024, TEX_H = 64, FONT_PX = 40;

    private int prog, tex;
    private String shown;
    private float textW;
    private final FloatBuffer quad = Gl.floats(new float[16]);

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
        shown = null;
    }

    void release() {
        GLES20.glDeleteTextures(1, new int[] {tex}, 0);
        GLES20.glDeleteProgram(prog);
    }

    /** anchorX: 0 = text starts at ndcX, 0.5 = centred on it. heightPx is the line height on a 1080-row display. */
    void draw(String text, float ndcX, float ndcY, float anchorX, float heightPx, float[] rgba, Frame f) {
        if (text == null || text.isEmpty()) return;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        if (!text.equals(shown)) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            p.setTextSize(FONT_PX);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            Bitmap bmp = Bitmap.createBitmap(TEX_W, TEX_H, Bitmap.Config.ALPHA_8);
            new Canvas(bmp).drawText(text, 4, TEX_H - 18, p);
            textW = Math.min(TEX_W, p.measureText(text) + 8);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
            bmp.recycle();
            shown = text;
        }
        float scale = heightPx / TEX_H * Math.max(0.6f, f.pxScale);
        float w = textW * scale * 2f / f.width, h = TEX_H * scale * 2f / f.height;
        float x0 = ndcX - w * anchorX, y0 = ndcY - h / 2, u1 = textW / TEX_W;
        quad.position(0);
        quad.put(new float[] {x0, y0, 0, 1, x0 + w, y0, u1, 1, x0, y0 + h, 0, 0, x0 + w, y0 + h, u1, 0}).position(0);
        GLES20.glUseProgram(prog);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        int aPos = GLES20.glGetAttribLocation(prog, "aPos"), aUv = GLES20.glGetAttribLocation(prog, "aUv");
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(aUv);
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(prog, "uCol"), 1, rgba, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }
}

package io.github.alikh31.skyglass;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.util.ArrayList;
import java.util.List;

/** Screen-facing text labels anchored to directions, rendered from a texture atlas built at init. */
final class LabelLayer implements SkyLayer {
    static final class Item {
        final String text;
        final float[] pos;
        final float[] rgba;
        final boolean besidePoint;
        Item(String text, float[] pos, float[] rgba, boolean besidePoint) {
            this.text = text; this.pos = pos; this.rgba = rgba; this.besidePoint = besidePoint;
        }
    }

    private static final String VS =
            "uniform mat4 uMvp; uniform vec2 uPx;\n" +
            "attribute vec3 aPos; attribute vec2 aOff; attribute vec2 aUv; attribute vec4 aCol;\n" +
            "varying vec2 vUv; varying vec4 vCol;\n" +
            "void main(){ vec4 c = uMvp * vec4(aPos,1.0); c.xy += aOff * uPx * c.w;\n" +
            "  gl_Position = c; vUv = aUv; vCol = aCol; }\n";
    private static final String FS =
            "precision mediump float; uniform sampler2D uTex; varying vec2 vUv; varying vec4 vCol;\n" +
            "void main(){ float a = texture2D(uTex, vUv).a * vCol.a; gl_FragColor = vec4(vCol.rgb * a, a); }\n";
    private static final int ATLAS = 1024, FONT_PX = 30, PAD = 4, STRIDE = 11;

    private final List<Item> items;
    private final boolean skySpace;
    private int prog, vbo, tex, vertexCount;

    LabelLayer(List<Item> items, boolean skySpace) {
        this.items = items;
        this.skySpace = skySpace;
    }

    @Override public void init() {
        prog = Gl.program(VS, FS);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextSize(FONT_PX);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setLetterSpacing(0.06f);
        Paint.FontMetrics fm = p.getFontMetrics();
        int rowH = (int) Math.ceil(fm.descent - fm.ascent) + PAD * 2;
        Bitmap bmp = Bitmap.createBitmap(ATLAS, ATLAS, Bitmap.Config.ALPHA_8);
        Canvas c = new Canvas(bmp);
        float[] v = new float[items.size() * 6 * STRIDE];
        int x = 0, y = 0, n = 0;
        for (Item it : items) {
            int w = (int) Math.ceil(p.measureText(it.text)) + PAD * 2;
            if (x + w > ATLAS) { x = 0; y += rowH; }
            if (y + rowH > ATLAS) break;
            c.drawText(it.text, x + PAD, y + PAD - fm.ascent, p);
            float u0 = x / (float) ATLAS, u1 = (x + w) / (float) ATLAS;
            float v0 = y / (float) ATLAS, v1 = (y + rowH) / (float) ATLAS;
            float scale = it.besidePoint ? 0.85f : 0.7f;
            float hw = w * scale, hh = rowH * scale;
            float ox = it.besidePoint ? 12 : -hw / 2, oy = -hh / 2;
            float[][] corners = {{ox, oy, u0, v1}, {ox + hw, oy, u1, v1}, {ox + hw, oy + hh, u1, v0},
                                 {ox, oy, u0, v1}, {ox + hw, oy + hh, u1, v0}, {ox, oy + hh, u0, v0}};
            for (float[] k : corners) {
                int o = n * STRIDE;
                System.arraycopy(it.pos, 0, v, o, 3);
                v[o + 3] = k[0]; v[o + 4] = k[1]; v[o + 5] = k[2]; v[o + 6] = k[3];
                System.arraycopy(it.rgba, 0, v, o + 7, 4);
                n++;
            }
            x += w;
        }
        vertexCount = n;
        vbo = Gl.vbo(v);
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        tex = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        bmp.recycle();
    }

    @Override public void draw(Frame f) {
        GLES20.glUseProgram(prog);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false,
                skySpace ? f.skyMvp : f.worldMvp, 0);
        float s = Math.max(0.6f, f.pxScale);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uPx"), 2f * s / f.width, 2f * s / f.height);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        Gl.attrib(prog, "aPos", 3, STRIDE, 0);
        Gl.attrib(prog, "aOff", 2, STRIDE, 3);
        Gl.attrib(prog, "aUv", 2, STRIDE, 5);
        Gl.attrib(prog, "aCol", 4, STRIDE, 7);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    static List<Item> skyLabels(SkyData d) {
        List<Item> out = new ArrayList<>();
        float[] star = {1f, 0.92f, 0.7f, 0.95f}, con = {0.55f, 0.7f, 1f, 0.6f};
        for (SkyData.Label l : d.labels) out.add(new Item(l.text, l.pos, l.star ? star : con, l.star));
        return out;
    }

    static List<Item> compassLabels() {
        String[] names = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            float[] p = new float[3];
            LineLayer.enu(Math.toRadians(2), Math.toRadians(i * 45), p, 0);
            float[] col = i == 0 ? new float[] {1f, 0.45f, 0.4f, 1f} : new float[] {0.45f, 0.9f, 0.6f, 0.85f};
            out.add(new Item(names[i], p, col, false));
        }
        return out;
    }
}

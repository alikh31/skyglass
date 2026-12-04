package io.github.alikh31.skyglass;

import android.opengl.GLES20;

final class StarLayer implements SkyLayer {
    private static final String VS =
            "uniform mat4 uMvp; uniform float uScale;\n" +
            "attribute vec3 aPos; attribute float aMag; attribute vec3 aCol;\n" +
            "varying vec4 vCol;\n" +
            "void main(){ gl_Position = uMvp * vec4(aPos,1.0);\n" +
            "  float b = max(5.8 - aMag, 0.0);\n" +
            "  gl_PointSize = (2.0 + 1.3 * pow(b, 1.4)) * uScale;\n" +
            "  vCol = vec4(aCol, clamp(0.35 + 0.15 * b, 0.35, 1.0)); }\n";
    private static final String FS =
            "precision mediump float; varying vec4 vCol;\n" +
            "void main(){ vec2 d = gl_PointCoord - 0.5; float r2 = dot(d,d) * 4.0;\n" +
            "  float a = exp(-r2 * 4.0) + 0.6 * exp(-r2 * 18.0);\n" +
            "  gl_FragColor = vec4(vCol.rgb * vCol.a * a, 1.0); }\n";

    private final SkyData data;
    private int prog, vbo;

    StarLayer(SkyData data) { this.data = data; }

    @Override public void init() {
        prog = Gl.program(VS, FS);
        float[] v = new float[data.starCount * 7];
        for (int i = 0; i < data.starCount; i++) {
            System.arraycopy(data.starPos, i * 3, v, i * 7, 3);
            v[i * 7 + 3] = data.starMag[i];
            System.arraycopy(data.starColor, i * 3, v, i * 7 + 4, 3);
        }
        vbo = Gl.vbo(v);
    }

    @Override public void draw(Frame f) {
        GLES20.glUseProgram(prog);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, f.skyMvp, 0);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uScale"), Math.max(0.6f, f.pxScale));
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        Gl.attrib(prog, "aPos", 3, 7, 0);
        Gl.attrib(prog, "aMag", 1, 7, 3);
        Gl.attrib(prog, "aCol", 3, 7, 4);
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, data.starCount);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }
}

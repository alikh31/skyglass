package io.github.alikh31.skyglass;

import android.opengl.GLES20;

/** GL_LINES in either catalog space (constellation figures) or world space (horizon grid). */
final class LineLayer implements SkyLayer {
    private static final String VS =
            "uniform mat4 uMvp; attribute vec3 aPos; void main(){ gl_Position = uMvp * vec4(aPos,1.0); }\n";
    private static final String FS =
            "precision mediump float; uniform vec4 uCol; void main(){ gl_FragColor = uCol; }\n";

    private final float[] verts;
    private final boolean skySpace;
    private final float[] color;
    private final float width;
    private int prog, vbo;

    LineLayer(float[] verts, boolean skySpace, float[] color, float width) {
        this.verts = verts;
        this.skySpace = skySpace;
        this.color = color;
        this.width = width;
    }

    @Override public void init() {
        prog = Gl.program(VS, FS);
        vbo = Gl.vbo(verts);
    }

    @Override public void draw(Frame f) {
        GLES20.glUseProgram(prog);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        GLES20.glLineWidth(Math.max(1f, width * f.pxScale));
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false,
                skySpace ? f.skyMvp : f.worldMvp, 0);
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(prog, "uCol"), 1, color, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        Gl.attrib(prog, "aPos", 3, 3, 0);
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, verts.length / 3);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    /** Horizon, 30° and 60° altitude circles, and azimuth spokes every 45°, in ENU. */
    static float[] horizonGrid() {
        java.util.ArrayList<Float> v = new java.util.ArrayList<>();
        for (int alt : new int[] {0, 30, 60}) {
            double a = Math.toRadians(alt);
            for (int i = 0; i < 144; i++) {
                double z0 = Math.toRadians(i * 2.5), z1 = Math.toRadians((i + 1) * 2.5);
                add(v, a, z0);
                add(v, a, z1);
            }
        }
        for (int az = 0; az < 360; az += 45)
            for (int alt = 0; alt < 80; alt += 5) {
                add(v, Math.toRadians(alt), Math.toRadians(az));
                add(v, Math.toRadians(alt + 5), Math.toRadians(az));
            }
        float[] out = new float[v.size()];
        for (int i = 0; i < out.length; i++) out[i] = v.get(i);
        return out;
    }

    static void enu(double alt, double az, float[] out, int off) {
        out[off] = (float) (Math.cos(alt) * Math.sin(az));
        out[off + 1] = (float) (Math.cos(alt) * Math.cos(az));
        out[off + 2] = (float) Math.sin(alt);
    }

    private static void add(java.util.ArrayList<Float> v, double alt, double az) {
        float[] p = new float[3];
        enu(alt, az, p, 0);
        v.add(p[0]); v.add(p[1]); v.add(p[2]);
    }
}

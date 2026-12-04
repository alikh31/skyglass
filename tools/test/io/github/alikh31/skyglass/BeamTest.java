package io.github.alikh31.skyglass;

/** The beam's path on the display for a level head facing north with the phone pointing straight ahead. */
public class BeamTest {
    static int fails;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (!ok) fails++; }

    static float[][] path(boolean left, float[] dir) {
        GlassesCalibration cal = new GlassesCalibration(1920, 1080, 2187, 2215, 960, 540, new double[] {1, 0, 0, 0});
        float[] proj = new float[16], view = new float[16], hand = new float[3];
        cal.projection(proj, 1920, 1080, 0.1f, 10f);
        Astro.viewFromQuat(new float[] {(float) Math.cos(Math.PI / 4), (float) Math.sin(Math.PI / 4), 0, 0}, view);   // level, facing north
        ArmModel.hand(0, dir, left, hand);
        float[][] out = new float[ArmModel.SAMPLES][];
        for (int i = 0; i < ArmModel.SAMPLES; i++) {
            float t = ArmModel.sampleDistance(i);
            float[] p = {hand[0] + dir[0] * t, hand[1] + dir[1] * t, hand[2] + dir[2] * t, 1}, e = new float[4], c = new float[4];
            for (int r = 0; r < 4; r++) for (int k = 0; k < 4; k++) e[r] += view[k * 4 + r] * p[k];
            for (int r = 0; r < 4; r++) for (int k = 0; k < 4; k++) c[r] += proj[k * 4 + r] * e[k];
            out[i] = new float[] {c[0] / c[3], c[1] / c[3], c[3]};
        }
        return out;
    }

    public static void main(String[] a) {
        float[] north = {0, 1, 0};
        float[] hand = new float[3];
        ArmModel.hand(0, north, false, hand);
        check("right hand is to the right, in front and below the head", hand[0] > 0.15 && hand[1] > 0.3 && hand[2] < -0.3, hand[0] + "," + hand[1] + "," + hand[2]);
        float[][] r = path(false, north), l = path(true, north);
        check("beam starts below and right of the view", r[0][0] > 1 && r[0][1] < -1, "ndc " + r[0][0] + "," + r[0][1]);
        check("beam ends at the centre (where the phone points)", Math.abs(r[23][0]) < 0.03 && Math.abs(r[23][1]) < 0.06, "ndc " + r[23][0] + "," + r[23][1]);
        boolean mono = true;
        for (int i = 1; i < r.length; i++) if (r[i][0] > r[i - 1][0] + 1e-6 || r[i][1] < r[i - 1][1] - 1e-6) mono = false;
        check("path runs steadily up and to the left towards the centre", mono, "");
        int enter = -1;
        for (int i = 0; i < r.length; i++) if (Math.abs(r[i][0]) <= 1 && Math.abs(r[i][1]) <= 1) { enter = i; break; }
        check("it enters the view through the bottom edge, right of centre", enter > 0 && r[enter][0] > 0.05 && r[enter - 1][1] < -1,
                "enters at ndc " + r[enter][0] + "," + r[enter][1] + ", " + ArmModel.sampleDistance(enter) + " m from the hand");
        check("left hand mirrors it", Math.abs(l[5][0] + r[5][0]) < 1e-4 && Math.abs(l[5][1] - r[5][1]) < 1e-4, "");
        check("heading approach takes the short way round", Math.abs(ArmModel.approachHeading(350, 10, 0.5) - 0) < 1e-9, "");
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails);
    }
}

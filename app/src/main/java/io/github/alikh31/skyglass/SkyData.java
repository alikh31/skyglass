package io.github.alikh31.skyglass;

import android.content.res.AssetManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Star catalog (d3-celestial, BSD-3) loaded from assets: stars.csv, lines.csv, constellations.csv. */
final class SkyData {
    static final class Label {
        final float[] pos = new float[3];
        final String text;
        final boolean star;
        Label(String text, boolean star) { this.text = text; this.star = star; }
    }

    float[] starPos;
    float[] starMag;
    float[] starColor;
    int starCount;
    float[] linePos;
    int lineVertexCount;
    final List<Label> labels = new ArrayList<>();

    private static SkyData cached;

    static synchronized SkyData load(AssetManager am) {
        if (cached != null) return cached;
        try {
            SkyData d = new SkyData();
            List<String[]> stars = csv(am, "stars.csv");
            d.starCount = stars.size();
            d.starPos = new float[d.starCount * 3];
            d.starMag = new float[d.starCount];
            d.starColor = new float[d.starCount * 3];
            for (int i = 0; i < d.starCount; i++) {
                String[] s = stars.get(i);
                Astro.equatorial(Double.parseDouble(s[0]), Double.parseDouble(s[1]), d.starPos, i * 3);
                d.starMag[i] = Float.parseFloat(s[2]);
                bvToRgb(Float.parseFloat(s[3]), d.starColor, i * 3);
                if (s.length > 4 && !s[4].isEmpty()) {
                    Label l = new Label(s[4], true);
                    System.arraycopy(d.starPos, i * 3, l.pos, 0, 3);
                    d.labels.add(l);
                }
            }
            List<String[]> lines = csv(am, "lines.csv");
            d.lineVertexCount = lines.size() * 2;
            d.linePos = new float[d.lineVertexCount * 3];
            for (int i = 0; i < lines.size(); i++) {
                String[] s = lines.get(i);
                Astro.equatorial(Double.parseDouble(s[0]), Double.parseDouble(s[1]), d.linePos, i * 6);
                Astro.equatorial(Double.parseDouble(s[2]), Double.parseDouble(s[3]), d.linePos, i * 6 + 3);
            }
            for (String[] s : csv(am, "constellations.csv")) {
                Label l = new Label(Constellations.name(s[2]), false);
                Astro.equatorial(Double.parseDouble(s[0]), Double.parseDouble(s[1]), l.pos, 0);
                d.labels.add(l);
            }
            cached = d;
            return d;
        } catch (IOException e) {
            throw new IllegalStateException("catalog assets missing", e);
        }
    }

    private static List<String[]> csv(AssetManager am, String name) throws IOException {
        List<String[]> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(am.open(name), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) if (!line.isEmpty()) out.add(line.split(",", -1));
        }
        return out;
    }

    /** Approximate star colour from the B-V index: blue-white through white to orange-red. */
    static void bvToRgb(float bv, float[] out, int off) {
        float t = Math.max(0f, Math.min(1f, (bv + 0.3f) / 2.0f));
        float[][] stops = {{0.62f, 0.72f, 1f}, {0.85f, 0.9f, 1f}, {1f, 0.98f, 0.92f}, {1f, 0.85f, 0.6f}, {1f, 0.7f, 0.45f}};
        float f = t * (stops.length - 1);
        int i = Math.min((int) f, stops.length - 2);
        float k = f - i;
        for (int c = 0; c < 3; c++) out[off + c] = stops[i][c] + (stops[i + 1][c] - stops[i][c]) * k;
    }
}

package io.github.alikh31.skyglass;

import android.content.Context;

/** The night sky for the observer's place and time: stars, constellation figures, names, horizon grid. */
final class SkySource implements Source {
    private final Context ctx;
    private SkyData data;
    private SkyLayer grid, compass, figures, stars, names;
    private final float[] ptr = new float[3];
    private volatile String hover;

    SkySource(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    @Override public String title() { return "Sky"; }

    @Override public void init() {
        data = SkyData.load(ctx.getAssets());
        grid = new LineLayer(LineLayer.horizonGrid(), false, new float[] {0.05f, 0.22f, 0.12f, 1f}, 1.5f);
        compass = new LabelLayer(LabelLayer.compassLabels(), false);
        figures = new LineLayer(data.linePos, true, new float[] {0.12f, 0.2f, 0.42f, 1f}, 1.5f);
        stars = new StarLayer(data);
        names = new LabelLayer(LabelLayer.skyLabels(data), true);
        for (SkyLayer l : new SkyLayer[] {grid, compass, figures, stars, names}) l.init();
    }

    @Override public void draw(Frame f) {
        if (Settings.grid) { grid.draw(f); compass.draw(f); }
        if (Settings.lines) figures.draw(f);
        stars.draw(f);
        if (Settings.labels) names.draw(f);
        hover = nearestName(f);
    }

    /** The named star or constellation within 2° of the pointer. */
    private String nearestName(Frame f) {
        PointerHub.I.direction(ptr);
        float[] m = f.eqToWorld;
        float ex = m[0] * ptr[0] + m[1] * ptr[1] + m[2] * ptr[2];
        float ey = m[4] * ptr[0] + m[5] * ptr[1] + m[6] * ptr[2];
        float ez = m[8] * ptr[0] + m[9] * ptr[1] + m[10] * ptr[2];
        float best = (float) Math.cos(Math.toRadians(2.0));
        String name = null;
        for (SkyData.Label l : data.labels) {
            float d = l.pos[0] * ex + l.pos[1] * ey + l.pos[2] * ez;
            if (d > best || (name != null && l.star && d > best - 1e-4f)) { best = Math.max(best, d); name = l.text; }
        }
        return name;
    }

    @Override public void release() { }

    @Override public String hover() { return hover; }
}

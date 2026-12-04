package io.github.alikh31.skyglass;

/** Per-frame state handed to every layer. */
final class Frame {
    final float[] view = new float[16];
    final float[] proj = new float[16];
    /** Equatorial (catalog) to ENU world for the observer's time and place. */
    final float[] eqToWorld = new float[16];
    /** proj * view (world space). */
    final float[] worldMvp = new float[16];
    /** proj * view * eqToWorld (catalog space). */
    final float[] skyMvp = new float[16];
    int width, height;
    /** Which eye this pass draws: 0 left, 1 right, -1 when both eyes see the same image. */
    int eye = -1;
    /** Pixel scale relative to a 1080-pixel-tall display. */
    float pxScale;
}

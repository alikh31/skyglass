package io.github.alikh31.skyglass;

/**
 * One drawable layer of the glasses view. Layers are created on the GL thread. Black is transparent on
 * the XREAL optical see-through displays, so a layer only adds light: draw nothing where the real world
 * should show through.
 */
interface SkyLayer {
    void init();

    void draw(Frame f);
}

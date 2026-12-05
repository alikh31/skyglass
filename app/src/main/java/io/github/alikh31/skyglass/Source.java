package io.github.alikh31.skyglass;

/**
 * Something the glasses can show. start/stop bracket the time the source is selected (any thread);
 * init/draw/release run on the render thread with the GL context current. The context can be recreated, so
 * init may be called again after release. Black is transparent on the glasses: draw only what should be lit.
 */
interface Source {
    int MOVE = 0, DOWN = 1, UP = 2, CLICK = 3;
    int BTN_A = 1, BTN_B = 2, BTN_GRIP = 4, BTN_MENU = 8, BTN_STICK = 16;

    String title();

    default void start() { }

    default void stop() { }

    void init();

    void draw(Frame f);

    void release();

    /** Pointer activity in world angles: heading (degrees clockwise from the frame's north) and altitude. */
    default void onPointer(int event, double headingDeg, double altDeg, boolean down) { }

    /** The on-screen controller: thumbstick position (-1..1, up and right positive) and pressed buttons (BTN_*). */
    default void onInput(float stickX, float stickY, int buttons) { }

    /** Moves the content so its centre is at this heading (user asked to recentre). */
    default void recenter(double headingDeg) { }

    /** Short text for the glasses and the phone while the source has nothing to show (connecting, refused). */
    default String status() { return null; }

    /** True while the content has a separate image per eye; the glasses are then switched to side-by-side mode. */
    default boolean wantsStereo() { return false; }

    /** Short text shown beside the pointer, or null. */
    default String hover() { return null; }
}

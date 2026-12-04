package io.github.alikh31.skyglass;

import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

final class HighRate {
    private HighRate() {}

    /** Nothing of the system (status bar, taskbar, window controls) on the glasses; they would float in the view. */
    static void hideSystemBars(Window w) {
        if (w == null) return;
        w.setDecorFitsSystemWindows(false);
        w.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        android.view.View decor = w.getDecorView();
        decor.post(() -> {
            android.view.WindowInsetsController c = decor.getWindowInsetsController();
            if (c == null) return;
            c.hide(android.view.WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        });
    }

    /** Asks for the display's highest refresh rate at its current resolution (the One Pro offers 120 Hz). */
    static void apply(Window w, Display d) {
        if (w == null || d == null) return;
        Display.Mode cur = d.getMode(), best = cur;
        for (Display.Mode m : d.getSupportedModes())
            if (m.getPhysicalWidth() == cur.getPhysicalWidth() && m.getPhysicalHeight() == cur.getPhysicalHeight()
                    && m.getRefreshRate() > best.getRefreshRate()) best = m;
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.preferredDisplayModeId = best.getModeId();
        lp.preferredRefreshRate = best.getRefreshRate();
        w.setAttributes(lp);
    }
}

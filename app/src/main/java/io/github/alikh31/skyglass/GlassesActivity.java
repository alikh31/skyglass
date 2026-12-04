package io.github.alikh31.skyglass;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

/**
 * Same view as GlassesPresentation, but as an activity launched onto the glasses display. Used when the
 * glasses' display group is asleep (an activity may turn its screen on, a Presentation may not) and when
 * the external display runs as a desktop.
 */
public final class GlassesActivity extends Activity {
    private PacedSkyView view;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTurnScreenOn(true);
        setShowWhenLocked(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        HighRate.apply(getWindow(), getDisplay());
        HighRate.hideSystemBars(getWindow());
        view = new PacedSkyView(this);
        view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        setContentView(view);
    }

}

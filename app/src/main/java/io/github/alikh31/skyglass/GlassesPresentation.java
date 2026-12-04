package io.github.alikh31.skyglass;

import android.app.Presentation;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;

/** Full-screen sky on the glasses (the phone's external display) while MainActivity is in front. */
final class GlassesPresentation extends Presentation {
    private PacedSkyView view;

    GlassesPresentation(Context outer, Display display) {
        super(outer, display);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        HighRate.apply(getWindow(), getDisplay());
        HighRate.hideSystemBars(getWindow());
        view = new PacedSkyView(getContext());
        setContentView(view);
    }

    @Override public void dismiss() {
        super.dismiss();
    }

    @Override protected void onStop() {
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
    }
}

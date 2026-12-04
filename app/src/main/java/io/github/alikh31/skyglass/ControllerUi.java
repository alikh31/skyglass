package io.github.alikh31.skyglass;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * The phone screen: a pointer pad with Sources / Recenter / Lock / Settings, and the pages behind those
 * buttons (source list, QR scanner, settings).
 */
final class ControllerUi {
    static final int CAMERA_REQUEST = 7;
    private static final int BG = 0xFF0B0F14, PANEL = 0xFF161D26, ACCENT = 0xFF59D9FF, TEXT = 0xFFE6EDF3, DIM = 0xFF8B98A5;

    final FrameLayout root;
    private final MainActivity a;
    private final float dp;
    private final LinearLayout controller, sources, settings, qr;
    private final LinearLayout sourcesList, settingsList;
    private final ScrollView settingsScroll;
    private final TextView title, subtitle, unlock, diagnostics;
    private final LinearLayout header, bar;
    private final PadView pad;
    private final TextureView qrPreview;
    private QrScanner scanner;
    private View debugPreview;
    private View page;
    private boolean locked;

    ControllerUi(MainActivity activity) {
        a = activity;
        dp = a.getResources().getDisplayMetrics().density;
        root = new FrameLayout(a);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets b = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return WindowInsets.CONSUMED;
        });

        // Controller page
        controller = column();
        header = column();
        header.setPadding(px(20), px(14), px(20), px(10));
        title = text("", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        subtitle = text("", 13, DIM);
        header.addView(title);
        header.addView(subtitle);
        header.setOnClickListener(v -> showSources());
        controller.addView(header);
        pad = new PadView(a);
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        padLp.setMargins(px(12), px(4), px(12), px(8));
        controller.addView(pad, padLp);
        bar = new LinearLayout(a);
        bar.setPadding(px(8), 0, px(8), px(10));
        barButton("Sources", v -> showSources());
        View rc = barButton("Recenter", v -> { a.recenter(false); toast("Pointer centred. Hold Recenter to bring the content here too."); });
        rc.setOnLongClickListener(v -> { a.recenter(true); toast("Pointer and content centred on your view"); return true; });
        barButton("Lock", v -> setLocked(true));
        barButton("Settings", v -> showSettings());
        controller.addView(bar);
        unlock = text("Hold here to unlock", 15, DIM);
        unlock.setGravity(Gravity.CENTER);
        unlock.setPadding(0, px(18), 0, px(24));
        unlock.setVisibility(View.GONE);
        Runnable doUnlock = () -> setLocked(false);
        unlock.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { unlock.setText("Keep holding…"); v.postDelayed(doUnlock, 800); }
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                v.removeCallbacks(doUnlock);
                unlock.setText("Hold here to unlock");
            }
            return true;
        });
        controller.addView(unlock);

        // Sources page
        sources = column();
        sources.addView(pageTitle("Sources"));
        sourcesList = column();
        ScrollView ss = new ScrollView(a);
        ss.addView(sourcesList);
        sources.addView(ss, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Settings page
        settings = column();
        settings.addView(pageTitle("Settings"));
        settingsList = column();
        settingsScroll = new ScrollView(a);
        settingsScroll.addView(settingsList);
        settings.addView(settingsScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        diagnostics = text("", 11, DIM);
        diagnostics.setTypeface(Typeface.MONOSPACE);
        diagnostics.setPadding(px(16), px(8), px(16), px(24));

        // QR page
        qr = column();
        qr.addView(pageTitle("Scan a source"));
        TextView hint = text("Point the camera at the QR code shown by the source.", 14, DIM);
        hint.setPadding(px(20), 0, px(20), px(12));
        qr.addView(hint);
        qrPreview = new TextureView(a);
        int w = a.getResources().getDisplayMetrics().widthPixels - px(24);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(w, w * 4 / 3);
        qlp.gravity = Gravity.CENTER_HORIZONTAL;
        qr.addView(qrPreview, qlp);

        for (View p : new View[] {controller, sources, settings, qr}) {
            p.setVisibility(View.GONE);
            root.addView(p, new FrameLayout.LayoutParams(-1, -1));
        }
        show(controller);
        refresh();
    }

    // --- pages -------------------------------------------------------------------------------------

    private void show(View p) {
        if (page == qr && p != qr) stopScanner();
        if (page != null) page.setVisibility(View.GONE);
        page = p;
        p.setVisibility(View.VISIBLE);
    }

    void showController() { show(controller); refresh(); }

    /** Development only: the glasses view in a strip on the phone, for working without the glasses. */
    void showDebugPreview() {
        if (debugPreview != null) return;
        debugPreview = new PacedSkyView(a);
        int w = a.getResources().getDisplayMetrics().widthPixels;
        controller.addView(debugPreview, 1, new LinearLayout.LayoutParams(w, w * 9 / 16));
    }

    /** Returns true if Back was used up (a page was closed, or the screen is locked). */
    boolean onBack() {
        if (locked) return true;
        if (page == controller) return false;
        showController();
        return true;
    }

    void refresh() {
        Source s = SourceHub.I.current();
        title.setText(s == null ? "No source" : s.title());
        String st = s == null ? null : s.status();
        subtitle.setText(st != null ? st : a.glassesSummary());
        if (page == settings) diagnostics.setText(a.diagnostics());
    }

    void toast(String message) { Toast.makeText(a, message, Toast.LENGTH_SHORT).show(); }

    private void setLocked(boolean l) {
        locked = l;
        bar.setVisibility(l ? View.GONE : View.VISIBLE);
        unlock.setVisibility(l ? View.VISIBLE : View.GONE);
        unlock.setText("Hold here to unlock");
        header.setEnabled(!l);
        header.setAlpha(l ? 0.35f : 1f);
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = l ? 0.02f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        a.getWindow().setAttributes(lp);
        pad.invalidate();
    }

    // --- sources -----------------------------------------------------------------------------------

    private void showSources() {
        sourcesList.removeAllViews();
        Source cur = SourceHub.I.current();
        sourcesList.addView(sourceRow("Sky", "Stars and constellations for your place and time", cur instanceof SkySource,
                () -> { a.selectSky(); showController(); }, null));
        for (SourceAddress ad : a.remotes) {
            boolean on = cur instanceof RemoteSource && ((RemoteSource) cur).address().sameSource(ad);
            sourcesList.addView(sourceRow(ad.name, ad.uri.getHost() + ":" + ad.uri.getPort(), on,
                    () -> { a.selectRemote(ad); showController(); },
                    () -> { a.forgetRemote(ad); showSources(); }));
        }
        sourcesList.addView(sectionHeader("Add a remote source"));
        sourcesList.addView(actionRow("Scan QR code", "The source shows a code with its address and pairing code", this::showScanner));
        sourcesList.addView(actionRow("Enter address", "For example 192.168.1.20:8791", this::askAddress));
        show(sources);
    }

    private View sourceRow(String name, String detail, boolean selected, Runnable open, Runnable remove) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(panel(selected ? ACCENT : 0));
        row.setPadding(px(16), px(12), px(8), px(12));
        LinearLayout texts = column();
        TextView n = text(name, 17, TEXT);
        texts.addView(n);
        texts.addView(text(selected ? detail + " · showing now" : detail, 13, DIM));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        if (remove != null) {
            TextView x = text("Remove", 13, DIM);
            x.setPadding(px(12), px(10), px(12), px(10));
            x.setOnClickListener(v -> remove.run());
            row.addView(x);
        }
        row.setOnClickListener(v -> open.run());
        return margin(row);
    }

    private void askAddress() {
        LinearLayout box = column();
        box.setPadding(px(20), px(8), px(20), 0);
        EditText addr = new EditText(a), code = new EditText(a);
        addr.setHint("Address, e.g. 192.168.1.20:8791");
        addr.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        code.setHint("Pairing code (if the source shows one)");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(addr);
        box.addView(code);
        new AlertDialog.Builder(a).setTitle("Remote source").setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    try {
                        SourceAddress first = SourceAddress.parse(addr.getText().toString());
                        String c = code.getText().toString().trim();
                        String full = first.uri.toString();
                        if (!c.isEmpty() && first.code.isEmpty()) full += (first.uri.getRawQuery() == null ? "?" : "&") + "code=" + c;
                        a.selectRemote(SourceAddress.parse(full));
                        showController();
                    } catch (IllegalArgumentException e) {
                        toast("Address not understood: " + e.getMessage());
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void showScanner() {
        show(qr);
        if (!a.hasCameraPermission()) { a.requestPermissions(new String[] {Manifest.permission.CAMERA}, CAMERA_REQUEST); return; }
        startScanner();
    }

    void cameraPermissionResult(boolean granted) {
        if (page != qr) return;
        if (granted) startScanner();
        else { toast("Camera access is needed to scan a code. You can type the address instead."); showSources(); }
    }

    private void startScanner() {
        stopScanner();
        scanner = new QrScanner(a, qrPreview, new QrScanner.Callback() {
            @Override public void onCode(String text) {
                try {
                    SourceAddress ad = SourceAddress.parse(text);
                    a.selectRemote(ad);
                    toast("Connecting to " + ad.name);
                    showController();
                } catch (IllegalArgumentException e) {
                    toast("That code is not a Sky Glass source");
                    if (page == qr) startScanner();
                }
            }

            @Override public void onError(String message) { toast(message); if (page == qr) showSources(); }
        });
        scanner.start();
    }

    void stopScanner() {
        if (scanner != null) scanner.stop();
        scanner = null;
    }

    // --- settings ----------------------------------------------------------------------------------

    private void showSettings() {
        int y = settingsScroll.getScrollY();
        LinearLayout l = settingsList;
        l.removeAllViews();
        PoseHub hub = PoseHub.I;

        l.addView(sectionHeader("Pointer"));
        l.addView(choiceRow("Pointer", null, () -> PointerHub.MODE_NAMES[Settings.pointerMode], () -> {
            Settings.pointerMode = 1 - Settings.pointerMode;
            PointerHub.I.recenterToHead();
        }));
        l.addView(choiceRow("Pointing hand", "The beam starts where this hand holds the phone", () -> Settings.leftHand ? "Left" : "Right",
                () -> Settings.leftHand = !Settings.leftHand));
        l.addView(stepRow("Touchpad speed", null, () -> Math.round(Settings.padDegPerPx / 0.05f * 100) + "%",
                () -> Settings.padDegPerPx = Math.max(0.0125f, Settings.padDegPerPx / 1.25f),
                () -> Settings.padDegPerPx = Math.min(0.2f, Settings.padDegPerPx * 1.25f)));
        l.addView(choiceRow("Show pointer in the glasses", null, () -> Settings.pointerVisible ? "On" : "Off",
                () -> Settings.pointerVisible = !Settings.pointerVisible));

        l.addView(sectionHeader("View"));
        l.addView(choiceRow("Lens shade", "How dark the glasses' lenses are", () -> GlassesControl.SHADE_NAMES[Settings.shade], () -> {
            Settings.shade = (Settings.shade + 1) % 3;
            a.applyShade();
        }));
        l.addView(stepRow("Delay compensation", "Raise if the picture trails your head, lower if it overshoots", () -> Settings.extraMs + " ms",
                () -> Settings.extraMs = Math.max(0, Settings.extraMs - 2), () -> Settings.extraMs = Math.min(60, Settings.extraMs + 2)));
        l.addView(choiceRow("Stream aiming", Settings.aimZonePct > 0
                        ? "The remote picture stays put while you look around inside a zone, and re-centres when you leave it"
                        : "The remote picture is re-rendered for every head movement",
                () -> Settings.aimZonePct == 0 ? "Off: every movement" : Settings.aimZonePct <= 40 ? "Small zones" : "Large zones",
                () -> Settings.aimZonePct = Settings.aimZonePct == 0 ? 60 : Settings.aimZonePct > 40 ? 35 : 0));
        l.addView(stepRow("Stream margin", "How much wider than your view the remote picture is. Smaller is sharper, but the edge shows sooner on fast turns",
                () -> Settings.streamMarginPct == 0 ? "Automatic" : Settings.streamMarginPct + "%",
                () -> Settings.streamMarginPct = Math.max(0, Settings.streamMarginPct - 5),
                () -> Settings.streamMarginPct = Math.min(100, Settings.streamMarginPct + 5)));
        l.addView(choiceRow("Updates inside the zone", "How often your head position goes to the source while you stay inside a zone (no effect with stream aiming off)",
                () -> Settings.aimRate == 0 ? "Slow (2 to 20 a second)" : Settings.aimRate == 1 ? "Medium (8 to 40)" : "Fast (20 to 60)",
                () -> Settings.aimRate = (Settings.aimRate + 1) % 3));
        l.addView(choiceRow("Smoothing", "Steadies small head movements; adds a little lag", () -> HeadSmoother.NAMES[Settings.smooth],
                () -> Settings.smooth = (Settings.smooth + 1) % 3));
        l.addView(stepRow("Picture size", "Adjust if things look too spread out or too squeezed",
                () -> String.format(Locale.ROOT, "×%.2f", 1f / Settings.glassesFovScale),
                () -> Settings.glassesFovScale = Math.min(2f, Settings.glassesFovScale + 0.02f),
                () -> Settings.glassesFovScale = Math.max(0.5f, Settings.glassesFovScale - 0.02f)));
        l.addView(actionRow("Level the horizon", String.format(Locale.ROOT, "Look at the real horizon, then tap. Now %+.1f°", hub.pitchTrimDeg()), () -> {
            if (hub.glassesLive()) hub.levelGlasses(); else toast("Connect the glasses first");
        }));
        l.addView(actionRow("Reset level", null, () -> hub.setPitchTrimDeg(0)));
        l.addView(choiceRow("Compass", Settings.compassAuto
                        ? (hub.compassLocked() ? "North and the phone beam follow the magnetometers of the glasses and the phone"
                            : "Look around slowly (left, right, up, down) until the glasses' compass has learned its offset")
                        : "North is set by hand with Align compass; the beam is relative to Recenter",
                () -> Settings.compassAuto ? (hub.compassLocked() ? "Automatic" : "Learning…") : "Manual", () -> {
                    Settings.compassAuto = !Settings.compassAuto;
                    PointerHub.I.autoAlign();
                }));
        if (!Settings.compassAuto) l.addView(actionRow("Align compass", "Point the phone where you are looking, then tap", () -> {
            if (hub.glassesLive()) { hub.recenterGlasses(); PointerHub.I.recenterToHead(); } else toast("Connect the glasses first");
        }));

        l.addView(sectionHeader("Sky"));
        l.addView(choiceRow("Constellation lines", null, () -> Settings.lines ? "On" : "Off", () -> Settings.lines = !Settings.lines));
        l.addView(choiceRow("Names", null, () -> Settings.labels ? "On" : "Off", () -> Settings.labels = !Settings.labels));
        l.addView(choiceRow("Horizon grid", null, () -> Settings.grid ? "On" : "Off", () -> Settings.grid = !Settings.grid));
        l.addView(actionRow("Location", String.format(Locale.ROOT, "%.2f, %.2f (%s)", Settings.lat, Settings.lon, Settings.locationSource), a::editLocation));

        l.addView(sectionHeader("Glasses"));
        l.addView(choiceRow("Show on the glasses as", "Switch if the glasses stay blank", () -> Settings.outputAsActivity ? "Window" : "Presentation", () -> {
            Settings.outputAsActivity = !Settings.outputAsActivity;
            a.outputChanged();
        }));

        l.addView(choiceRow("3D output", Settings.stereoOutput == Settings.STEREO_FULL_SBS
                        ? "For stereo sources the app switches the glasses to 3840×1080 (60 Hz), and back for others"
                        : Settings.stereoOutput == Settings.STEREO_HALF_SBS
                        ? "Also turn on 3D Mode: Half SBS in the glasses' menu. If the picture becomes a fixed screen, press Recenter."
                        : "Off: both eyes see the left-eye picture of stereo sources",
                () -> Settings.STEREO_NAMES[Settings.stereoOutput], () -> {
                    Settings.stereoOutput = (Settings.stereoOutput + 2) % 3;
                    a.assertFollow();
                }));

        l.addView(sectionHeader("Diagnostics"));
        diagnostics.setText(a.diagnostics());
        if (diagnostics.getParent() != null) ((LinearLayout) diagnostics.getParent()).removeView(diagnostics);
        l.addView(diagnostics);
        show(settings);
        settingsScroll.post(() -> settingsScroll.scrollTo(0, y));
    }

    private void changed(Runnable change) {
        change.run();
        Settings.save(a.prefs);
        showSettings();
    }

    private View choiceRow(String label, String detail, Supplier<String> value, Runnable next) {
        LinearLayout row = settingRow(label, detail);
        TextView v = text(value.get(), 15, ACCENT);
        row.addView(v);
        row.setOnClickListener(x -> changed(next));
        return margin(row);
    }

    private View stepRow(String label, String detail, Supplier<String> value, Runnable minus, Runnable plus) {
        LinearLayout row = settingRow(label, detail);
        row.addView(stepButton("−", minus));
        TextView v = text(value.get(), 15, ACCENT);
        v.setGravity(Gravity.CENTER);
        v.setMinWidth(px(64));
        row.addView(v);
        row.addView(stepButton("+", plus));
        return margin(row);
    }

    private View stepButton(String label, Runnable change) {
        TextView b = text(label, 22, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(panel(DIM));
        b.setMinWidth(px(44));
        b.setMinHeight(px(40));
        b.setOnClickListener(x -> changed(change));
        return b;
    }

    private View actionRow(String label, String detail, Runnable action) {
        LinearLayout row = settingRow(label, detail);
        row.setOnClickListener(x -> { action.run(); if (page == settings) changed(() -> { }); });
        return margin(row);
    }

    private LinearLayout settingRow(String label, String detail) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(panel(0));
        row.setPadding(px(16), px(10), px(12), px(10));
        row.setMinimumHeight(px(56));
        LinearLayout texts = column();
        texts.addView(text(label, 16, TEXT));
        if (detail != null) texts.addView(text(detail, 12, DIM));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.rightMargin = px(8);
        row.addView(texts, lp);
        return row;
    }

    // --- small view helpers ------------------------------------------------------------------------

    private int px(int dps) { return Math.round(dps * dp); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable panel(int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL);
        g.setCornerRadius(px(12));
        if (stroke != 0) g.setStroke(px(1), stroke);
        return g;
    }

    private View margin(View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(12), px(4), px(12), px(4));
        v.setLayoutParams(lp);
        return v;
    }

    private View sectionHeader(String s) {
        TextView t = text(s.toUpperCase(Locale.ROOT), 12, DIM);
        t.setLetterSpacing(0.08f);
        t.setPadding(px(22), px(18), px(16), px(4));
        return t;
    }

    private View pageTitle(String s) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(8), px(8), px(16), px(4));
        TextView back = text("‹", 30, ACCENT);
        back.setPadding(px(12), 0, px(14), px(4));
        back.setOnClickListener(v -> showController());
        row.addView(back);
        TextView t = text(s, 22, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(t);
        return row;
    }

    private View barButton(String label, View.OnClickListener l) {
        TextView b = text(label, 14, TEXT);
        b.setGravity(Gravity.CENTER);
        b.setBackground(panel(0));
        b.setMinHeight(px(52));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(px(4), 0, px(4), 0);
        bar.addView(b, lp);
        return b;
    }

    /** The pointer surface: aim-and-tap in beam mode, drag-and-tap in touchpad mode. Works while locked. */
    private final class PadView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float downX, downY, lastX, lastY, travel;
        private long downAt;
        private boolean touching;

        PadView(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            float r = px(18);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(touching ? 0xFF1B2733 : PANEL);
            c.drawRoundRect(0, 0, getWidth(), getHeight(), r, r, paint);
            paint.setColor(locked ? 0xFF4A5560 : DIM);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(px(16));
            boolean beam = Settings.pointerMode == PointerHub.BEAM;
            c.drawText(beam ? "Aim the phone to point" : "Drag to move the pointer", getWidth() / 2f, getHeight() / 2f - px(10), paint);
            paint.setTextSize(px(13));
            c.drawText(locked ? "Tap to click · screen locked" : "Tap to click", getWidth() / 2f, getHeight() / 2f + px(14), paint);
            if (touching) {
                paint.setColor(ACCENT);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(px(2));
                c.drawCircle(lastX, lastY, px(26), paint);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            boolean beam = Settings.pointerMode == PointerHub.BEAM;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = lastX = e.getX(); downY = lastY = e.getY();
                    travel = 0;
                    downAt = e.getEventTime();
                    touching = true;
                    if (beam) PointerHub.I.press(true);
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getX() - lastX, dy = e.getY() - lastY;
                    travel += Math.abs(dx) + Math.abs(dy);
                    if (!beam) PointerHub.I.drag(dx, dy);
                    lastX = e.getX(); lastY = e.getY();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    touching = false;
                    if (beam) PointerHub.I.press(false);
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getEventTime() - downAt < 350 && travel < px(24)) PointerHub.I.click();
                    break;
                default:
                    return false;
            }
            invalidate();
            return true;
        }
    }
}

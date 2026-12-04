package io.github.alikh31.skyglass;

import android.content.Context;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.util.Log;
import android.view.Choreographer;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/**
 * The glasses view. One frame per display refresh, each drawn for a specific refresh: the vsync callback
 * names the refreshes still reachable, the frame takes the earliest one, predicts the head pose for that
 * instant and stamps the buffer with it. A free-running loop (GLSurfaceView) let the draw-to-display delay
 * wander between 31 and 47 ms and repeated about one frame in eight, which showed as shaking in a turn.
 * Measure with: dumpsys SurfaceFlinger --timestats (present2present, desired2present of the SurfaceView[] layer).
 */
final class PacedSkyView extends SurfaceView implements SurfaceHolder.Callback {
    private static final String TAG = "SkyGlass/Paced";
    private final GlassRenderer renderer;
    private HandlerThread thread;
    private Handler handler;
    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surf = EGL14.EGL_NO_SURFACE;
    private Choreographer choreographer;
    private volatile boolean running;
    private long lastTarget, periodNs = 8_333_333L;
    private int samples;

    private long statStart;
    private int statFrames, statLate, statSkipped;
    private double leadSum, leadSq, drawSum;
    private long lastCb, lastFrameTime, lastFrameEnd, lastFrameStart;
    private int gapLogs;
    private int cbGaps, noTimeline, slowDraw;
    private double cbGapMax, drawMax, swapMax, cbLateMax;

    PacedSkyView(Context c) {
        super(c);
        renderer = new GlassRenderer();
        getHolder().addCallback(this);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        thread = new HandlerThread("sky-render", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        thread.start();
        handler = new Handler(thread.getLooper());
        Surface surface = holder.getSurface();
        float hz = getDisplay() != null ? getDisplay().getRefreshRate() : 120f;
        handler.post(() -> start(surface, hz));
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        if (handler != null) handler.post(() -> { if (running) renderer.onSurfaceChanged(w, h); });
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        HandlerThread t = thread;
        if (t == null) return;
        handler.post(this::stop);
        t.quitSafely();
        try { t.join(1500); } catch (InterruptedException ignored) { }
        thread = null;
        handler = null;
    }

    private void start(Surface surface, float hz) {
        try {
            periodNs = (long) (1e9 / hz);
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] v = new int[2];
            if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) throw new IllegalStateException("eglInitialize");
            samples = Settings.msaa;
            EGLConfig config = samples > 0 ? config(samples) : null;
            if (config == null) { config = config(0); samples = 0; }
            if (config == null) throw new IllegalStateException("no EGL config");
            ctx = EGL14.eglCreateContext(dpy, config, EGL14.EGL_NO_CONTEXT,
                    new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surf = EGL14.eglCreateWindowSurface(dpy, config, surface, new int[] {EGL14.EGL_NONE}, 0);
            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new IllegalStateException("eglMakeCurrent");
            renderer.onContextCreated(hz);
            int[] wh = new int[2];
            EGL14.eglQuerySurface(dpy, surf, EGL14.EGL_WIDTH, wh, 0);
            EGL14.eglQuerySurface(dpy, surf, EGL14.EGL_HEIGHT, wh, 1);
            renderer.onSurfaceChanged(wh[0], wh[1]);
            choreographer = Choreographer.getInstance();
            running = true;
            Log.i(TAG, "started " + wh[0] + "x" + wh[1] + " @ " + hz + " Hz, msaa " + samples);
            schedule();
        } catch (RuntimeException e) {
            Log.e(TAG, "render start failed", e);
            PoseHub.I.renderInfo = "render start failed: " + e.getMessage();
            stop();
        }
    }

    private EGLConfig config(int msaa) {
        int[] attrs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_SAMPLE_BUFFERS, msaa > 0 ? 1 : 0, EGL14.EGL_SAMPLES, msaa, EGL14.EGL_NONE};
        EGLConfig[] out = new EGLConfig[1];
        int[] n = new int[1];
        return EGL14.eglChooseConfig(dpy, attrs, 0, out, 0, 1, n, 0) && n[0] > 0 ? out[0] : null;
    }

    private void stop() {
        running = false;
        if (dpy != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx);
        }
        surf = EGL14.EGL_NO_SURFACE;
        ctx = EGL14.EGL_NO_CONTEXT;
    }

    private void schedule() {
        if (!running) return;
        if (Build.VERSION.SDK_INT >= 33) choreographer.postVsyncCallback(vsync);
        else choreographer.postFrameCallback(t -> { frame(t + 3 * periodNs, t + periodNs); schedule(); });
    }

    private final Choreographer.VsyncCallback vsync = Build.VERSION.SDK_INT < 33 ? null : data -> {
        if (!running) return;
        long now = System.nanoTime(), target = 0, deadline = 0;
        if (lastCb != 0) {
            double gap = (now - lastCb) / 1e6;
            cbGapMax = Math.max(cbGapMax, gap);
            if (gap > periodNs * 1.5e-6) {
                cbGaps++;
                if (gapLogs++ < 2) Log.i("SkyGlass/Gap", String.format(java.util.Locale.ROOT,
                        "gap %.1f ms | vsync-time step %.1f ms | this callback %.1f ms after its vsync time | prev frame took %.1f ms, ended %.1f ms before this callback | timelines %d",
                        gap, (data.getFrameTimeNanos() - lastFrameTime) / 1e6, (now - data.getFrameTimeNanos()) / 1e6,
                        (lastFrameEnd - lastFrameStart) / 1e6, (now - lastFrameEnd) / 1e6, data.getFrameTimelines().length));
            }
        }
        lastCb = now;
        lastFrameTime = data.getFrameTimeNanos();
        cbLateMax = Math.max(cbLateMax, (now - data.getFrameTimeNanos()) / 1e6);
        int policy = Settings.policy;
        long floor = lastTarget + periodNs / 2;
        if (policy == 0) {
            // The system's preferred refresh (one refresh of slack); a later one only if that is gone.
            Choreographer.FrameTimeline p = data.getPreferredFrameTimeline();
            if (p.getDeadlineNanos() - now >= 1_000_000L && p.getExpectedPresentationTimeNanos() > floor) {
                target = p.getExpectedPresentationTimeNanos();
                deadline = p.getDeadlineNanos();
            }
        }
        if (target == 0) {
            long margin = policy == 0 ? 1_000_000L : Settings.marginUs * 1000L;
            for (Choreographer.FrameTimeline tl : data.getFrameTimelines()) {
                long dl = tl.getDeadlineNanos(), ep = tl.getExpectedPresentationTimeNanos();
                if (dl - now < margin) continue;
                if (policy == 1 ? ep < lastTarget - periodNs / 2 : policy == 3 ? ep <= floor - periodNs : ep <= floor) continue;
                if (target == 0 || ep < target) { target = ep; deadline = dl; }
            }
        }
        if (policy == 3 && target != 0) {
            // One refresh of slack: the refresh after the earliest reachable one.
            long first = target, next = 0, nextDl = 0;
            for (Choreographer.FrameTimeline tl : data.getFrameTimelines()) {
                long ep = tl.getExpectedPresentationTimeNanos();
                if (ep > first + periodNs / 2 && (next == 0 || ep < next)) { next = ep; nextDl = tl.getDeadlineNanos(); }
            }
            if (next != 0) { target = next; deadline = nextDl; }
        }
        if (target == 0) {
            noTimeline++;
            schedule();
            return;
        }
        if (policy == 1 && lastTarget != 0 && target <= floor) {
            schedule();
            return;
        }
        if (lastTarget != 0 && target - lastTarget > periodNs * 3 / 2) statSkipped += (int) ((target - lastTarget) / periodNs) - 1;
        // Ask for the next refresh before drawing: a frame that runs long must not cost the following one.
        schedule();
        frame(target, deadline);
    };

    private void frame(long target, long deadline) {
        long t0 = System.nanoTime();
        renderer.drawFrame(target);
        long tDraw = System.nanoTime();
        // Half a refresh early: the display system re-estimates its vsync times, and a stamp exactly on the
        // boundary counts as "not due yet" about half the time, which shows the frame one refresh late.
        EGLExt.eglPresentationTimeANDROID(dpy, surf, target - Settings.stampUs * 1000L);
        EGL14.eglSwapBuffers(dpy, surf);
        long t1 = System.nanoTime();
        lastTarget = target;
        lastFrameStart = t0; lastFrameEnd = t1;
        drawMax = Math.max(drawMax, (tDraw - t0) / 1e6);
        swapMax = Math.max(swapMax, (t1 - tDraw) / 1e6);
        if (t1 - t0 > 5_000_000L) {
            slowDraw++;
            if (gapLogs++ < 2) Log.i("SkyGlass/Slow", String.format(java.util.Locale.ROOT,
                    "frame %.1f ms = pose+draw calls %.1f + stamp+swap %.1f | started %.1f ms after callback time",
                    (t1 - t0) / 1e6, (tDraw - t0) / 1e6, (t1 - tDraw) / 1e6, (t0 - lastCb) / 1e6));
        }

        double lead = (target - t0) / 1e6;
        statFrames++;
        leadSum += lead; leadSq += lead * lead; drawSum += (t1 - t0) / 1e6;
        if (t1 > deadline) statLate++;
        if (statStart == 0) statStart = t1;
        if (t1 - statStart > 1_000_000_000L) {
            double n = statFrames, ml = leadSum / n;
            PoseHub hub = PoseHub.I;
            hub.pipelineMs = (float) ml;
            hub.renderInfo = String.format(java.util.Locale.ROOT,
                    "%.0f fps paced, shown %.1f±%.1f ms after pose, draw %.1f ms, late %d, skipped %d, msaa %d",
                    n * 1e9 / (t1 - statStart), ml, Math.sqrt(Math.max(0, leadSq / n - ml * ml)), drawSum / n,
                    statLate, statSkipped, samples);
            Log.i("SkyGlass/Loop", String.format(java.util.Locale.ROOT,
                    "callback gaps>1.5T %d (max %.1f ms), callback lateness max %.1f ms, no-timeline %d, slow frames %d, draw max %.1f ms, swap max %.1f ms",
                    cbGaps, cbGapMax, cbLateMax, noTimeline, slowDraw, drawMax, swapMax));
            gapLogs = 0;
            cbGaps = 0; noTimeline = 0; slowDraw = 0; cbGapMax = 0; drawMax = 0; swapMax = 0; cbLateMax = 0;
            Log.i("SkyGlass/Timing", hub.renderInfo + " | extra " + Settings.extraMs + " ms, margin " + Settings.marginUs + " us | " + hub.arrivalInfo);
            statStart = t1; statFrames = 0; statLate = 0; statSkipped = 0; leadSum = 0; leadSq = 0; drawSum = 0;
        }
    }
}

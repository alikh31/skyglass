package io.github.alikh31.skyglass;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;

/** Content pushed by another machine on the same network over the source contract (docs/SOURCE-CONTRACT.md). */
final class RemoteSource implements Source {
    interface Net {
        /** An unconnected socket on the network remote sources live on (Wi-Fi, not the glasses' USB link). */
        Socket socket() throws IOException;
    }

    private static final String TAG = "SkyGlass/Remote";
    private final SourceAddress address;
    private final Net net;
    private final PanoSource pano = new PanoSource();
    private final ViewportLayer viewport = new ViewportLayer();
    private volatile boolean welcomed, viewportKind, stereo;
    private final VideoDecoder decoder = new VideoDecoder();
    private int videoIn, lastShown;
    private long videoStatAt, videoBytes;
    private volatile boolean running;
    private volatile WsClient ws;
    private volatile String status = "Connecting…";
    private volatile String name;
    private volatile double poseHz;
    private Thread thread, poseThread, decodeThread;
    /** The newest viewport frame not yet decoded. A newer one replaces it, so decoding never falls behind the stream. */
    private final java.util.concurrent.atomic.AtomicReference<Object[]> latestFrame = new java.util.concurrent.atomic.AtomicReference<>();
    private final Object frameSignal = new Object();
    private int statShown, statDropped;
    private long statStart, statAgeSum, statDecodeSum;
    volatile String streamInfo = "";

    RemoteSource(SourceAddress address, Net net) {
        this.address = address;
        this.net = net;
        this.name = address.name;
        viewport.video = decoder;
    }

    SourceAddress address() { return address; }

    @Override public String title() { return name; }

    @Override public String status() { return status; }

    @Override public void start() {
        running = true;
        status = "Connecting to " + address.uri.getHost() + "…";
        thread = new Thread(this::run, "remote-source");
        thread.start();
        poseThread = new Thread(this::poseLoop, "remote-pose");
        poseThread.start();
        decodeThread = new Thread(this::decodeLoop, "remote-decode");
        decodeThread.start();
    }

    @Override public void stop() {
        running = false;
        WsClient w = ws;
        if (w != null) w.close();
        if (thread != null) thread.interrupt();
        if (poseThread != null) poseThread.interrupt();
        if (decodeThread != null) decodeThread.interrupt();
        pano.clear();
        viewport.clear();
        stereo = false;
    }

    private void run() {
        int attempt = 0;
        while (running) {
            boolean fatal = false;
            try {
                InetAddress host = InetAddress.getByName(address.uri.getHost());
                if (!SourceAddress.isLocalNetwork(host)) {
                    status = "Refused: " + address.uri.getHost() + " is not on this network";
                    return;
                }
                WsClient w = WsClient.connect(net.socket(), address.uri, 4000);
                ws = w;
                float[] disp = GlassRenderer.display();
                w.sendText(SourceProtocol.hello(address.code, (int) disp[0], (int) disp[1], disp[2], disp[3], disp[4], Settings.stereoOutput != Settings.STEREO_OFF));
                status = "Waiting for " + name + "…";
                attempt = 0;
                Reader r = new Reader();
                w.readLoop(r);
                fatal = r.refused;
                if (!fatal && running) status = "Disconnected from " + name + ", retrying…";
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, address.uri + ": " + e);
                if (running) status = "Cannot reach " + address.uri.getHost() + ":" + address.uri.getPort() + ", retrying…";
            } finally {
                WsClient w = ws;
                ws = null;
                welcomed = false;
                if (w != null) w.close();
            }
            if (fatal) return;
            try { Thread.sleep(Math.min(5000, 700L << Math.min(attempt++, 3))); } catch (InterruptedException e) { return; }
        }
    }

    private final class Reader implements WsClient.Listener {
        private SourceProtocol.Pano next;
        private SourceProtocol.ViewFrame nextFrame;
        boolean refused;

        @Override public void onText(String text) throws IOException {
            try {
                JSONObject o = new JSONObject(text);
                switch (o.optString("type")) {
                    case "welcome":
                        if (!o.optString("name").isEmpty()) name = o.optString("name");
                        poseHz = Math.max(0, Math.min(120, o.optDouble("poseHz", 0)));
                        viewportKind = "viewport".equals(o.optString("kind"));
                        welcomed = true;
                        Log.i(TAG, "welcome from " + name + ", kind " + o.optString("kind") + ", poseHz " + poseHz);
                        break;
                    case "error":
                        refused = true;
                        status = "Refused by " + name + ": " + o.optString("reason", "no reason given");
                        Log.w(TAG, status);
                        break;
                    case "pano":
                        next = SourceProtocol.Pano.parse(o);
                        nextFrame = null;
                        break;
                    case "frame":
                        nextFrame = SourceProtocol.ViewFrame.parse(o);
                        next = null;
                        break;
                    default:
                        Log.i(TAG, "ignored message type " + o.optString("type"));
                }
            } catch (JSONException e) {
                throw new IOException("bad message from source: " + e.getMessage());
            }
        }

        @Override public void onBinary(byte[] data) throws IOException {
            SourceProtocol.ViewFrame vf = nextFrame;
            nextFrame = null;
            if (vf != null) {
                if (vf.bytes != data.length) throw new IOException("frame announced " + vf.bytes + " bytes, got " + data.length);
                if (vf.format.equals("h264")) { videoFrame(vf, data); return; }
                Object[] job = {vf, data, System.currentTimeMillis()};
                if (Settings.decodeInline) { showFrame(job); return; }
                if (latestFrame.getAndSet(job) != null) synchronized (RemoteSource.this) { statDropped++; }
                synchronized (frameSignal) { frameSignal.notify(); }
                return;
            }
            SourceProtocol.Pano h = next;
            next = null;
            if (h == null) return;
            if (h.bytes != data.length) throw new IOException("pano announced " + h.bytes + " bytes, got " + data.length);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / opt.inSampleSize > PanoSource.maxTextureSize) opt.inSampleSize *= 2;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opt);
            if (bmp == null) { status = name + " sent an image that could not be decoded"; return; }
            float[] q = new float[4];
            PoseHub.I.pose(q);
            pano.setImage(bmp, h, Astro.forwardHeadingDeg(q));
            stereo = pano.stereo();
            status = null;
            Log.i(TAG, "pano " + h.id + " " + bmp.getWidth() + "x" + bmp.getHeight() + " " + h.stereo + " (" + data.length + " bytes)");
        }
    }

    private void videoFrame(SourceProtocol.ViewFrame vf, byte[] data) {
        decoder.queue(data, vf);
        if (vf.t != lastPoseT) {
            // First frame rendered for a newly sent pose: request-to-arrival time, plus decode and display.
            lastPoseT = vf.t;
            double sample = System.currentTimeMillis() - vf.t + 25;
            if (vf.t > 0 && sample > 0 && sample < 1000) latencyMs += 0.2 * (sample - latencyMs);
        }
        srcFovH = vf.fovH;
        srcFovV = vf.fovV;
        stereo = !vf.stereo.equals("mono");
        String err = decoder.error;
        status = err != null ? name + ": " + err : viewport.hasFrame() ? null : "Starting video from " + name + "…";
        videoIn++;
        videoBytes += data.length;
        long now = System.currentTimeMillis();
        if (videoStatAt == 0) videoStatAt = now;
        if (now - videoStatAt < 3000) return;
        int shown = viewport.shownFrames;
        double secs = (now - videoStatAt) / 1000.0;
        streamInfo = String.format(java.util.Locale.ROOT, "H.264 %s %.0f°x%.0f°, %.0f frames/s received, %.0f shown, %.1f Mbit/s, new view after %.0f ms%s",
                vf.stereo, vf.fovH, vf.fovV, videoIn / secs, (shown - lastShown) / secs, videoBytes * 8 / secs / 1e6, latencyMs,
                Settings.aimZonePct > 0 ? String.format(java.util.Locale.ROOT, ", zone ±%.1f°x±%.1f°, %d refreshes in it, %d re-aims outside", zoneH, zoneV, refreshes, reaims) : "");
        reaims = 0;
        refreshes = 0;
        Log.i(TAG, "viewport " + streamInfo);
        videoStatAt = now; videoIn = 0; videoBytes = 0; lastShown = shown;
    }

    private void decodeLoop() {
        try {
            while (running) {
                Object[] job = latestFrame.getAndSet(null);
                if (job == null) {
                    synchronized (frameSignal) { if (latestFrame.get() == null) frameSignal.wait(500); }
                    continue;
                }
                showFrame(job);
            }
        } catch (InterruptedException ignored) { }
    }

    /** job: {ViewFrame, byte[] image, Long receive time}. */
    private void showFrame(Object[] job) {
        SourceProtocol.ViewFrame vf = (SourceProtocol.ViewFrame) job[0];
        byte[] data = (byte[]) job[1];
        long t0 = System.nanoTime();
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (b == null) return;
        viewport.setFrame(b, vf);
        srcFovH = vf.fovH;
        srcFovV = vf.fovV;
        stereo = !vf.stereo.equals("mono");
        status = null;
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (statStart == 0) statStart = now;
            statShown++;
            statDecodeSum += (System.nanoTime() - t0) / 1_000_000;
            if (vf.t > 0) statAgeSum += now - vf.t;
            if (now - statStart >= 3000) {
                streamInfo = String.format(java.util.Locale.ROOT, "%dx%d %s, %.0f frames/s shown, %d dropped, %d ms behind your head, decode %d ms",
                        b.getWidth(), b.getHeight(), vf.stereo, statShown * 1000.0 / (now - statStart), statDropped,
                        statAgeSum / statShown, statDecodeSum / statShown);
                Log.i(TAG, "viewport " + streamInfo + (Settings.decodeInline ? " [inline decode]" : ""));
                statStart = now; statShown = 0; statDropped = 0; statAgeSum = 0; statDecodeSum = 0;
            }
        }
    }

    /** Head speeds the picture must survive without showing its edge, degrees per second. */
    private static final double SPEED_H = 90, SPEED_V = 60;
    /**
     * Variable update rate inside the zone, by how much of the zone the head has used since the last view:
     * under 40% twice a second, 40-75% eight times, 75-100% twenty times; outside the zone at once.
     * A head that has moved less than STILL_DEG sends nothing (apart from the half-second repeat).
     */
    private static final double[] RANGE = {0.40, 0.75};
    /** Updates a second in the inner, middle and outer part of the zone, for the slow, medium and fast setting. */
    private static final double[][] RATES = {{2, 8, 20}, {8, 20, 40}, {20, 40, 60}};
    private static final double STILL_DEG = 0.5;
    volatile int refreshes;
    private final float[] aimQ = {1, 0, 0, 0};
    private boolean aimSet;
    private long aimT, lastPoseT, preferAt;
    private volatile double srcFovH, srcFovV, zoneH, zoneV;
    /** Time from asking the source for a new view until that view is on screen, ms (measured, smoothed). */
    private volatile double latencyMs = 110;
    volatile int reaims;

    /**
     * The pose the source is asked to render for. With zones on it stays put while the head is inside the
     * zone, so the source keeps rendering one steady view and the phone alone follows the head. The zone is
     * what is left of the picture's spare angle after the distance the head can travel while a new view is on
     * its way: zone = (stream angle - glasses angle) / 2 - speed x latency. Inside it the view is refreshed
     * at a slow rate (see RATES); leaving it re-centres at once. Every new view is centred on where the head
     * will be when it arrives. Returns true when the pose changed.
     */
    private boolean aim(float[] head) {
        boolean zones = Settings.aimZonePct > 0;
        if (zones && aimSet && srcFovH > 0) {
            float[] d = GlassRenderer.display();
            double lat = latencyMs / 1000;
            // With a fixed margin the zone is a share of the spare picture (it cannot also cover the latency);
            // otherwise it is what is left after the distance the head travels while a new view arrives.
            double spareH = (srcFovH - d[2]) / 2, spareV = (srcFovV - d[3]) / 2;
            if (Settings.streamMarginPct > 0) {
                zoneH = Math.max(0.3, spareH * Settings.aimZonePct / 100.0);
                zoneV = Math.max(0.3, spareV * Settings.aimZonePct / 100.0);
            } else {
                zoneH = Math.max(2, spareH - SPEED_H * lat - 1);
                zoneV = Math.max(2, spareV - SPEED_V * lat - 1);
            }
            double dYaw = ((Astro.forwardHeadingDeg(head) - Astro.forwardHeadingDeg(aimQ)) % 360 + 540) % 360 - 180;
            dYaw *= Math.cos(Math.toRadians(Astro.forwardAltitudeDeg(head)));
            double dPitch = Astro.forwardAltitudeDeg(head) - Astro.forwardAltitudeDeg(aimQ);
            double dRoll = Astro.rollDeg(head) - Astro.rollDeg(aimQ);
            double used = Math.max(Math.abs(dYaw) / zoneH, Math.max(Math.abs(dPitch) / zoneV, Math.abs(dRoll) / 12));
            long since = System.currentTimeMillis() - aimT;
            if (used <= 1) {
                // Inside the zone the view is refreshed at a rate that rises towards the edge.
                if (Math.hypot(dYaw, dPitch) < Math.min(STILL_DEG, zoneH / 2) && Math.abs(dRoll) < 1) return false;
                int tier = used < RANGE[0] ? 0 : used < RANGE[1] ? 1 : 2;
                if (since < 1000 / RATES[Settings.aimRate][tier]) return false;
                refreshes++;
            } else {
                reaims++;
            }
            PoseHub.I.pose(aimQ, System.nanoTime() + (long) (Math.min(latencyMs, 100) * 1e6));
        } else {
            System.arraycopy(head, 0, aimQ, 0, 4);
        }
        aimSet = true;
        aimT = System.currentTimeMillis();
        return true;
    }

    /**
     * The stream angle that gives the wanted zone at the measured latency; asked of the source when it differs
     * from what it sends. Wider costs sharpness, so no wider than needed.
     */
    private void preferFov(WsClient w, long now) throws IOException {
        if (srcFovH <= 0 || now - preferAt < 5000) return;
        float[] d = GlassRenderer.display();
        double ideal;
        if (Settings.streamMarginPct > 0) {
            // A fixed margin: the picture is this much wider than the view (more pixels where you look).
            ideal = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(d[2] / 2)) * (1 + Settings.streamMarginPct / 100.0)));
            ideal = Math.max(30, Math.min(115, Math.rint(ideal)));
        } else {
            if (Settings.aimZonePct <= 0) return;
            double lat = latencyMs / 1000, wantH = Settings.aimZonePct > 40 ? 8 : 4, wantV = Settings.aimZonePct > 40 ? 5 : 3;
            double needH = d[2] + 2 * (wantH + SPEED_H * lat + 1), needV = d[3] + 2 * (wantV + SPEED_V * lat + 1);
            double aspect = Math.tan(Math.toRadians(srcFovH / 2)) / Math.tan(Math.toRadians(srcFovV / 2));
            double fromV = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(needV / 2)) * aspect));
            ideal = Math.max(55, Math.min(115, Math.rint(Math.max(needH, fromV))));
        }
        preferAt = now;
        if (Math.abs(ideal - srcFovH) < 2) return;
        Log.i(TAG, String.format(java.util.Locale.ROOT, "asking the source for a %.0f° wide view (now %.0f°, latency %.0f ms)", ideal, srcFovH, latencyMs));
        w.sendText(SourceProtocol.prefer(ideal));
    }

    private long lastPoseSent;

    private void poseLoop() {
        float[] q = new float[4];
        while (running) {
            double hz = poseHz;
            WsClient w = ws;
            try {
                if (hz > 0 && w != null && welcomed) {
                    PoseHub.I.pose(q);
                    long now = System.currentTimeMillis();
                    // Only a changed pose is news; a repeat every half second keeps the source in step.
                    if (aim(q) || now - lastPoseSent > 500) {
                        w.sendText(SourceProtocol.pose(aimT, aimQ, Astro.forwardHeadingDeg(aimQ),
                                Astro.forwardAltitudeDeg(aimQ), Astro.rollDeg(aimQ)));
                        lastPoseSent = now;
                    }
                    String in = pendingInput.getAndSet(null);
                    if (in != null) w.sendText(in);
                    preferFov(w, now);
                    Thread.sleep((long) (1000 / hz));
                } else {
                    Thread.sleep(200);
                }
            } catch (IOException e) {
                try { Thread.sleep(200); } catch (InterruptedException ie) { return; }
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    @Override public void onPointer(int event, double headingDeg, double altDeg, boolean down) {
        WsClient w = ws;
        if (w == null || !welcomed) return;
        double[] uv = viewportKind ? null : pano.uv(headingDeg, altDeg);
        String kind = event == MOVE ? "move" : event == DOWN ? "down" : event == UP ? "up" : "click";
        String msg = SourceProtocol.pointer(kind, headingDeg, altDeg, uv == null ? null : uv[0], uv == null ? null : uv[1], down);
        new Thread(() -> { try { w.sendText(msg); } catch (IOException ignored) { } }, "remote-pointer").start();
    }

    private final java.util.concurrent.atomic.AtomicReference<String> pendingInput = new java.util.concurrent.atomic.AtomicReference<>();

    /** Sent from the pose loop, so only the newest state goes out and messages cannot overtake each other. */
    @Override public void onInput(float stickX, float stickY, int buttons) { pendingInput.set(SourceProtocol.input(stickX, stickY, buttons)); }

    @Override public void recenter(double headingDeg) { pano.recenter(headingDeg); }

    @Override public boolean wantsStereo() { return stereo; }

    @Override public void init() { pano.init(); viewport.init(); }

    @Override public void draw(Frame f) {
        if (viewportKind) viewport.draw(f); else pano.draw(f);
    }

    @Override public void release() { pano.release(); viewport.release(); }
}

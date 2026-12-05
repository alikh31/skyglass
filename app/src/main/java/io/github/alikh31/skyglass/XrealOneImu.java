package io.github.alikh31.skyglass;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * XREAL One / One Pro head tracking: TCP sensor stream over the glasses' USB network adapter. Android
 * brings it up as Ethernet networks (one per glasses address, e.g. eth0 169.254.2.0/24 and eth1
 * 169.254.1.0/24); the socket is bound to the matching one, otherwise it would route out over Wi-Fi.
 */
final class XrealOneImu implements GlassesImu {
    private static final String TAG = "SkyGlass/OneImu";
    private final ConnectivityManager cm;
    private final int usbDeviceId, pid;
    private volatile boolean running;
    private final java.util.Map<Network, LinkProperties> ethernet = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Socket socket;
    private Thread thread;
    private volatile GlassesControl control;
    private boolean modeSetUp;
    private Integer savedMode, savedStabilizer;
    private volatile boolean stereoOn;
    private volatile int regularEdid = GlassesControl.EDID_REGULAR_DEFAULT;

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onLinkPropertiesChanged(Network n, LinkProperties lp) { ethernet.put(n, lp); }

        @Override public void onLost(Network n) { ethernet.remove(n); }
    };

    XrealOneImu(ConnectivityManager cm, int usbDeviceId, int pid) {
        this.cm = cm;
        this.usbDeviceId = usbDeviceId;
        this.pid = pid;
    }

    @Override public int usbDeviceId() { return usbDeviceId; }

    @Override public void start() {
        running = true;
        PoseHub.I.glassesModel = XrealOneProtocol.modelName(pid);
        PoseHub.I.glassesVFov = XrealOneProtocol.verticalFovDeg(pid);
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        try {
            cm.registerNetworkCallback(req, callback);
        } catch (RuntimeException e) {
            Log.w(TAG, "registerNetworkCallback failed", e);
        }
        thread = new Thread(this::run, "xreal-one-imu");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    @Override public void stop() {
        running = false;
        restoreGlasses();
        closeSocket();
        if (thread != null) thread.interrupt();
        try { cm.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) { }
    }

    private void closeSocket() {
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    /** The Ethernet network whose subnet holds host (the glasses expose one per address). */
    private Network networkFor(String host) {
        try {
            java.net.InetAddress target = java.net.InetAddress.getByName(host);
            for (java.util.Map.Entry<Network, LinkProperties> e : ethernet.entrySet())
                for (android.net.LinkAddress la : e.getValue().getLinkAddresses())
                    if (sameSubnet(la.getAddress(), target, la.getPrefixLength())) return e.getKey();
        } catch (java.net.UnknownHostException ignored) { }
        return null;
    }

    static boolean sameSubnet(java.net.InetAddress a, java.net.InetAddress b, int prefix) {
        byte[] x = a.getAddress(), y = b.getAddress();
        if (x.length != y.length) return false;
        for (int i = 0; i < x.length && prefix > 0; i++, prefix -= 8) {
            int mask = prefix >= 8 ? 0xff : (0xff << (8 - prefix)) & 0xff;
            if ((x[i] & mask) != (y[i] & mask)) return false;
        }
        return true;
    }

    private void run() {
        PoseHub hub = PoseHub.I;
        int attempt = 0;
        while (running) {
            boolean any = false;
            for (String host : XrealOneProtocol.HOSTS) {
                if (!running) break;
                Network net = networkFor(host);
                if (net == null) continue;
                any = true;
                try {
                    Socket s = new Socket();
                    socket = s;
                    net.bindSocket(s);
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress(host, XrealOneProtocol.SENSOR_PORT), 1500);
                    hub.glassesStatus = "connected " + host;
                    if (hub.calibration == null) fetchCalibration(net, host);
                    if (!modeSetUp) { modeSetUp = true; setUpGlasses(net, host); }
                    Log.i(TAG, "sensor stream connected via " + ethernet.get(net).getInterfaceName() + " to " + host);
                    attempt = 0;
                    stream(s);
                } catch (IOException e) {
                    Log.w(TAG, "sensor " + host + ": " + e.getMessage());
                    if (running) hub.glassesStatus = String.format(java.util.Locale.ROOT,
                            "no sensor stream at %s:%d (%s)", host, XrealOneProtocol.SENSOR_PORT, e.getMessage());
                } finally {
                    closeSocket();
                }
            }
            if (!any) hub.glassesStatus = "waiting for the glasses' USB network (" + ethernet.size() + " Ethernet networks)";
            sleep(any ? Math.min(5000, 500L << Math.min(attempt++, 4)) : 300);
        }
        hub.glassesStatus = "not connected";
    }

    /** Follow mode + stabilizer off so the glasses show our frames head-locked, then the chosen shade. */
    private void setUpGlasses(Network net, String host) {
        control = new GlassesControl(() -> {
            Socket c = new Socket();
            net.bindSocket(c);
            c.setSoTimeout(1500);
            c.connect(new InetSocketAddress(host, GlassesCalibration.CONTROL_PORT), 1500);
            return c;
        });
        PoseHub.I.stereoCapable = true;
        new Thread(() -> {
            GlassesControl gc = control;
            StringBuilder info = new StringBuilder();
            try {
                savedMode = gc.get(GlassesControl.GET_SPATIAL_MODE);
                info.append("was ").append(modeName(savedMode));
            } catch (IOException e) { info.append("was ?"); Log.w(TAG, "mode get: " + e.getMessage()); }
            try {
                savedStabilizer = gc.get(GlassesControl.GET_STABILIZER);
                info.append(savedStabilizer != 0 ? " +stab" : "");
            } catch (IOException e) { Log.w(TAG, "stabilizer get: " + e.getMessage()); }
            try {
                gc.set(GlassesControl.SET_DISPLAY_MODE, 0);
                int edid = gc.get(GlassesControl.GET_EDID);
                if (edid != GlassesControl.EDID_WIDE) regularEdid = edid;
                else gc.set(GlassesControl.SET_EDID, regularEdid);
                Log.i(TAG, "display table entry " + edid + ", regular " + regularEdid);
            } catch (IOException | RuntimeException e) { Log.w(TAG, "regular input: " + e.getMessage()); }
            try {
                gc.set(GlassesControl.SET_SPATIAL_MODE, GlassesControl.MODE_FOLLOW);
                info.append(" → follow");
            } catch (IOException | RuntimeException e) {
                info.append(" → follow FAILED (").append(e.getMessage()).append(')');
                Log.w(TAG, "set follow: " + e.getMessage());
            }
            try {
                gc.set(GlassesControl.SET_STABILIZER, 0);
                info.append(", stab off");
            } catch (IOException | RuntimeException e) { Log.w(TAG, "stabilizer off: " + e.getMessage()); }
            try {
                String now = modeName(gc.get(GlassesControl.GET_SPATIAL_MODE));
                info.append(" (now ").append(now).append(')');
            } catch (IOException e) { Log.w(TAG, "mode re-read: " + e.getMessage()); }
            PoseHub.I.glassesModeInfo = info.toString();
            Log.i(TAG, "glasses mode: " + info);
            applyShade();
        }, "xreal-one-setup").start();
    }

    private static String modeName(int m) {
        return m >= 0 && m < GlassesControl.MODE_NAMES.length ? GlassesControl.MODE_NAMES[m] : "mode " + m;
    }

    /** Applies Settings.shade (0 light, 1 medium, 2 dark) on a background thread. */
    void applyShade() {
        GlassesControl gc = control;
        if (gc == null) return;
        int shade = Settings.shade;
        new Thread(() -> {
            try {
                gc.set(GlassesControl.SET_DIMMER, shade);
                PoseHub.I.shadeInfo = GlassesControl.SHADE_NAMES[shade];
                Log.i(TAG, "shade " + GlassesControl.SHADE_NAMES[shade]);
            } catch (IOException | RuntimeException e) {
                PoseHub.I.shadeInfo = "failed: " + e.getMessage();
                Log.w(TAG, "shade failed", e);
            }
        }, "xreal-one-shade").start();
    }

    /**
     * Switches the glasses between one shared image (regular) and one image per eye (side by side: the
     * display becomes 3840x1080). Returns false if the control link is not ready yet.
     */
    /** The side-by-side state the glasses last confirmed; null until the first confirmed switch. */
    volatile Boolean stereoConfirmed;

    boolean setStereo(boolean on) {
        GlassesControl gc = control;
        if (gc == null) return false;
        new Thread(() -> {
            try {
                gc.set(GlassesControl.SET_DISPLAY_MODE, on ? 1 : 0);
                int target = on ? GlassesControl.EDID_WIDE : regularEdid, current = gc.get(GlassesControl.GET_EDID);
                stereoOn = on;
                if (current != target) {
                    // The glasses reconnect their display to switch and sometimes ignore the request, so it only
                    // counts once a later call reads the wanted entry back (the caller asks again until then).
                    stereoConfirmed = null;
                    gc.set(GlassesControl.SET_EDID, target);
                    Log.i(TAG, "asked the glasses for " + (on ? "side by side" : "regular") + " display");
                } else {
                    stereoConfirmed = on;
                    Log.i(TAG, "display mode " + (on ? "side by side" : "regular"));
                }
                gc.set(GlassesControl.SET_SPATIAL_MODE, GlassesControl.MODE_FOLLOW);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "display mode switch failed (will retry): " + e.getMessage());
            }
        }, "xreal-one-stereo").start();
        return true;
    }

    /**
     * Puts the glasses back into the state this app needs: picture locked to the head (Follow), and regular
     * input unless full side-by-side is in use. The glasses switch to their own fixed virtual screen when
     * their 3D mode changes, and they cannot be asked which mode they are in, so this is sent again after
     * every 3D change and on Recenter.
     */
    void assertFollow() {
        GlassesControl gc = control;
        if (gc == null) return;
        boolean regular = Settings.stereoOutput == Settings.STEREO_OFF;
        new Thread(() -> {
            try {
                if (regular) { gc.set(GlassesControl.SET_DISPLAY_MODE, 0); stereoOn = false; }
                gc.set(GlassesControl.SET_SPATIAL_MODE, GlassesControl.MODE_FOLLOW);
                Log.i(TAG, "follow mode re-sent" + (regular ? ", regular input" : ""));
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "follow mode re-send failed: " + e.getMessage());
            }
        }, "xreal-one-follow").start();
    }

    /** Development: sends one request with the given body (hex) to the glasses and logs the raw reply. */
    void debugRpc(int cmd, String bodyHex) {
        GlassesControl gc = control;
        if (gc == null) { Log.w(TAG, "rpc: control link not ready"); return; }
        byte[] body = new byte[bodyHex.length() / 2];
        for (int i = 0; i < body.length; i++) body[i] = (byte) Integer.parseInt(bodyHex.substring(i * 2, i * 2 + 2), 16);
        new Thread(() -> {
            try {
                byte[] reply = gc.transact(cmd, body);
                StringBuilder hex = new StringBuilder();
                for (int i = 0; i < Math.min(reply.length, 96); i++) hex.append(String.format("%02x", reply[i]));
                Log.i(TAG, String.format("rpc 0x%04x body %s -> reply (%d bytes) %s", cmd, bodyHex, reply.length, hex));
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, String.format("rpc 0x%04x body %s failed: %s", cmd, bodyHex, e.getMessage()));
            }
        }, "xreal-one-rpc").start();
    }

    private void restoreGlasses() {
        GlassesControl gc = control;
        if (gc != null && stereoOn) {
            Thread t = new Thread(() -> {
                try {
                    gc.set(GlassesControl.SET_DISPLAY_MODE, 0);
                    gc.set(GlassesControl.SET_EDID, regularEdid);
                    stereoOn = false;
                    Log.i(TAG, "display mode back to regular");
                } catch (IOException | RuntimeException e) {
                    Log.w(TAG, "display mode restore failed: " + e.getMessage());
                }
            }, "xreal-one-restore-mode");
            t.start();
            try { t.join(2500); } catch (InterruptedException ignored) { }
        }
        Integer mode = savedMode, stab = savedStabilizer;
        if (gc == null || mode == null) return;
        Thread t = new Thread(() -> {
            try {
                if (stab != null && stab != 0) gc.set(GlassesControl.SET_STABILIZER, stab);
                gc.set(GlassesControl.SET_SPATIAL_MODE, mode);
                Log.i(TAG, "glasses restored to " + modeName(mode));
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "restore failed: " + e.getMessage());
            }
        }, "xreal-one-restore");
        t.start();
        try { t.join(2500); } catch (InterruptedException ignored) { }
    }

    private void fetchCalibration(Network net, String host) {
        new Thread(() -> {
            try (Socket c = new Socket()) {
                net.bindSocket(c);
                c.setSoTimeout(5000);
                c.connect(new InetSocketAddress(host, GlassesCalibration.CONTROL_PORT), 1500);
                String json = GlassesCalibration.fetchFactoryJson(new BufferedInputStream(c.getInputStream(), 1 << 16), c.getOutputStream());
                GlassesCalibration cal = GlassesCalibration.fromJson(json);
                PoseHub.I.setCalibration(cal);
                Log.i(TAG, cal.describe());
            } catch (IOException | org.json.JSONException | RuntimeException e) {
                PoseHub.I.calibrationInfo = "factory calibration failed: " + e.getMessage();
                Log.w(TAG, "factory calibration failed", e);
            }
        }, "xreal-one-calib").start();
    }

    private void stream(Socket s) throws IOException {
        XrealOneProtocol.Reader r = new XrealOneProtocol.Reader(new BufferedInputStream(s.getInputStream(), 1 << 16));
        XrealProtocol.Sample sample = new XrealProtocol.Sample();
        ImuPipeline pipe = new ImuPipeline();
        r.mag = pipe::mag;
        while (running && r.next(sample)) pipe.add(sample);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}

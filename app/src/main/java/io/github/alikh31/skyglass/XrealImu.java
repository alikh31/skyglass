package io.github.alikh31.skyglass;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.util.Log;

/** Streams the XREAL Air family IMU over the USB HID interface and fuses it into PoseHub. */
final class XrealImu implements GlassesImu {
    private static final String TAG = "SkyGlass/Imu";
    private final UsbManager usb;
    private final UsbDevice device;
    private volatile boolean running;
    private Thread thread;

    XrealImu(UsbManager usb, UsbDevice device) {
        this.usb = usb;
        this.device = device;
    }

    @Override public int usbDeviceId() { return device.getDeviceId(); }

    @Override public void start() {
        running = true;
        thread = new Thread(this::run, "xreal-imu");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    @Override public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void run() {
        PoseHub hub = PoseHub.I;
        int pid = device.getProductId();
        hub.glassesModel = XrealProtocol.modelName(pid);
        hub.glassesVFov = XrealProtocol.verticalFovDeg(pid);
        UsbInterface intf = null;
        int want = XrealProtocol.imuInterface(pid);
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            if (device.getInterface(i).getId() == want) intf = device.getInterface(i);
        }
        if (intf == null) { hub.glassesStatus = "IMU interface " + want + " not found"; return; }
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint e = intf.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_INT) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else out = e;
        }
        if (in == null) { hub.glassesStatus = "no IMU IN endpoint"; return; }
        UsbDeviceConnection conn = usb.openDevice(device);
        if (conn == null) { hub.glassesStatus = "USB open failed"; return; }
        try {
            if (!conn.claimInterface(intf, true)) { hub.glassesStatus = "claim interface failed"; return; }
            hub.glassesStatus = "starting IMU";
            send(conn, intf, out, XrealProtocol.command(XrealProtocol.CMD_IMU_STREAM, new byte[] {0}));
            byte[] buf = new byte[Math.max(in.getMaxPacketSize(), XrealProtocol.packetSize(pid))];
            for (int i = 0; i < 16; i++) conn.bulkTransfer(in, buf, buf.length, 20);
            send(conn, intf, out, XrealProtocol.command(XrealProtocol.CMD_IMU_STREAM, new byte[] {1}));

            ImuPipeline pipe = new ImuPipeline();
            XrealProtocol.Sample s = new XrealProtocol.Sample();
            int timeouts = 0;
            while (running) {
                int n = conn.bulkTransfer(in, buf, buf.length, 200);
                if (n <= 0) {
                    if (++timeouts == 10) {
                        hub.glassesStatus = "no IMU data, re-sending start";
                        send(conn, intf, out, XrealProtocol.command(XrealProtocol.CMD_IMU_STREAM, new byte[] {1}));
                        timeouts = 0;
                    }
                    continue;
                }
                timeouts = 0;
                if (!XrealProtocol.parse(buf, n, s)) continue;
                pipe.add(s);
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "IMU loop failed", e);
            hub.glassesStatus = "error: " + e.getMessage();
        } finally {
            try { send(conn, intf, out, XrealProtocol.command(XrealProtocol.CMD_IMU_STREAM, new byte[] {0})); } catch (RuntimeException ignored) { }
            conn.releaseInterface(intf);
            conn.close();
            if (!running) hub.glassesStatus = "not connected";
        }
    }

    private static void send(UsbDeviceConnection c, UsbInterface intf, UsbEndpoint out, byte[] p) {
        int r = out != null
                ? c.bulkTransfer(out, p, p.length, 200)
                : c.controlTransfer(0x21, 0x09, 0x0200, intf.getId(), p, p.length, 200);
        if (r < 0) Log.w(TAG, "command write failed");
    }

    /** Learns gyro bias whenever the glasses are held still. */
    static final class BiasTracker {
        float x, y, z;
        boolean calibrated;
        private float sx, sy, sz, still;
        private int n;

        void add(XrealProtocol.Sample s, float dt) {
            if (dt <= 0 || dt > 0.1f) return;
            float gx = s.gx - x, gy = s.gy - y, gz = s.gz - z;
            double a = Math.sqrt(s.ax * s.ax + s.ay * s.ay + s.az * s.az);
            boolean quiet = gx * gx + gy * gy + gz * gz < 0.03f * 0.03f && Math.abs(a - 9.81) < 0.6;
            if (!quiet) { still = 0; sx = sy = sz = 0; n = 0; return; }
            still += dt; sx += s.gx; sy += s.gy; sz += s.gz; n++;
            if (still >= 1.0f) {
                float k = calibrated ? 0.3f : 1f;
                x += (sx / n - x) * k; y += (sy / n - y) * k; z += (sz / n - z) * k;
                calibrated = true;
                still = 0; sx = sy = sz = 0; n = 0;
            }
        }
    }
}

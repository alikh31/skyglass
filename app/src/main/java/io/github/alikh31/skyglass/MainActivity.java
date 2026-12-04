package io.github.alikh31.skyglass;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The phone side: glasses connection (head tracking, display), the list of sources, and the controller
 * screen (ControllerUi). Nothing of the glasses view is mirrored here; the phone is the pointer.
 */
public final class MainActivity extends Activity implements SensorEventListener, DisplayManager.DisplayListener {
    private static final String ACTION_USB_PERMISSION = "io.github.alikh31.skyglass.USB_PERMISSION";
    private static final String TAG = "SkyGlass/Main";

    SharedPreferences prefs;
    private SensorManager sensors;
    private DisplayManager displays;
    private UsbManager usb;
    private LocationManager locations;
    private ControllerUi uiView;
    private GlassesPresentation presentation;
    private GlassesImu imu;
    private String usbInfo = "";
    private SkySource sky;
    /** Saved remote sources, as typed or scanned. */
    final List<SourceAddress> remotes = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float[] phoneQ = new float[4], pointerQ = new float[4];

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())) {
                if (imu != null && d != null && d.getDeviceId() == imu.usbDeviceId()) stopImu();
            } else if (ACTION_USB_PERMISSION.equals(i.getAction())) {
                if (d != null && i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) startImu(d);
                else PoseHub.I.glassesStatus = "USB permission denied";
            }
        }
    };

    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            applyLocation(l, "GPS");
            locations.removeUpdates(this);
        }
    };

    private int ticks;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            uiView.refresh();
            syncStereo();
            if (presentation != null && !presentation.isShowing()) showOnGlasses();
            if (++ticks % 4 == 0) Log.i("SkyGlass/Status", diagnostics().replace('\n', '|'));
            ui.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (relocateToPhone()) return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("sky", MODE_PRIVATE);
        Settings.load(prefs);
        updateMagneticModel();
        sensors = getSystemService(SensorManager.class);
        displays = getSystemService(DisplayManager.class);
        usb = getSystemService(UsbManager.class);
        locations = getSystemService(LocationManager.class);
        sky = new SkySource(this);
        loadRemotes();
        if (SourceHub.I.current() == null) restoreSource();
        uiView = new ControllerUi(this);
        setContentView(uiView.root);

        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, f);
        displays.registerDisplayListener(this, ui);
        requestLocation();
        handleUsbIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleUsbIntent(i);
    }

    @Override protected void onStart() {
        super.onStart();
        if (prefs == null) return;
        Sensor rv = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (rv != null) sensors.registerListener(this, rv, SensorManager.SENSOR_DELAY_FASTEST);
        Sensor game = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        if (game != null) sensors.registerListener(this, game, SensorManager.SENSOR_DELAY_FASTEST);
        scanUsb();
        showOnGlasses();
        ui.post(tick);
    }

    @Override protected void onResume() {
        super.onResume();
        relocateToPhone();
    }

    /**
     * The controller always runs on the phone screen; the glasses get the view as a presentation. If this
     * activity was launched or brought forward on another display (e.g. the glasses' desktop), start a fresh
     * task on the phone display and drop this one.
     */
    private boolean relocateToPhone() {
        Display own = getDisplay();
        if (own == null || own.getDisplayId() == Display.DEFAULT_DISPLAY) return false;
        Log.i(TAG, "launched on display " + own.getDisplayId() + ", moving to the phone");
        ActivityOptions o = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        Intent again = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        if (getIntent() != null && getIntent().getExtras() != null) again.putExtras(getIntent().getExtras());
        startActivity(again, o.toBundle());
        finishAndRemoveTask();
        return true;
    }

    @Override protected void onPause() {
        if (prefs != null) Settings.save(prefs);
        super.onPause();
    }

    @Override protected void onStop() {
        if (prefs == null) { super.onStop(); return; }
        sensors.unregisterListener(this);
        ui.removeCallbacks(tick);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (prefs == null) { super.onDestroy(); return; }
        uiView.stopScanner();
        dismissPresentation();
        stopImu();
        displays.unregisterDisplayListener(this);
        unregisterReceiver(usbReceiver);
        locations.removeUpdates(locationListener);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (!uiView.onBack()) super.onBackPressed();
    }

    // --- phone orientation -------------------------------------------------------------------

    @Override public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_GAME_ROTATION_VECTOR) {
            if (PoseHub.I.compassLocked()) return;
            SensorManager.getQuaternionFromVector(pointerQ, e.values);
            PointerHub.I.phone(pointerQ, e.timestamp, false);
        } else {
            SensorManager.getQuaternionFromVector(phoneQ, e.values);
            PoseHub.I.setPhone(phoneQ);
            if (PoseHub.I.compassLocked()) PointerHub.I.phone(phoneQ, e.timestamp, true);
        }
    }

    @Override public void onAccuracyChanged(Sensor s, int accuracy) { }

    // --- sources -------------------------------------------------------------------------------

    private final RemoteSource.Net net = () -> {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n.getSocketFactory().createSocket();
        }
        return new Socket();
    };

    void selectSky() {
        SourceHub.I.set(sky);
        prefs.edit().putString("source", "sky").apply();
    }

    /** Opens a remote source and remembers it. */
    void selectRemote(SourceAddress a) {
        boolean known = false;
        for (int i = 0; i < remotes.size(); i++)
            if (remotes.get(i).sameSource(a)) { remotes.set(i, a); known = true; }
        if (!known) remotes.add(a);
        saveRemotes();
        Source cur = SourceHub.I.current();
        if (!(cur instanceof RemoteSource) || !((RemoteSource) cur).address().uri.equals(a.uri)) SourceHub.I.set(new RemoteSource(a, net));
        prefs.edit().putString("source", a.uri.toString()).apply();
    }

    void forgetRemote(SourceAddress a) {
        remotes.remove(a);
        saveRemotes();
        Source cur = SourceHub.I.current();
        if (cur instanceof RemoteSource && ((RemoteSource) cur).address().sameSource(a)) selectSky();
    }

    private void restoreSource() {
        String last = prefs.getString("source", "sky");
        for (SourceAddress a : remotes)
            if (a.uri.toString().equals(last)) { SourceHub.I.set(new RemoteSource(a, net)); return; }
        SourceHub.I.set(sky);
    }

    private void loadRemotes() {
        remotes.clear();
        try {
            JSONArray arr = new JSONArray(prefs.getString("remotes", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                try {
                    SourceAddress ad = SourceAddress.parse(arr.getJSONObject(i).getString("address"));
                    boolean dup = false;
                    for (int k = 0; k < remotes.size(); k++) if (remotes.get(k).sameSource(ad)) { remotes.set(k, ad); dup = true; }
                    if (!dup) remotes.add(ad);
                } catch (IllegalArgumentException ignored) { }
            }
        } catch (JSONException ignored) { }
    }

    private void saveRemotes() {
        JSONArray arr = new JSONArray();
        try {
            for (SourceAddress a : remotes) arr.put(new JSONObject().put("address", a.uri.toString()));
        } catch (JSONException ignored) { }
        prefs.edit().putString("remotes", arr.toString()).apply();
    }

    /** Pointer to the view centre; long form also moves the content there. */
    void recenter(boolean content) {
        assertFollow();
        PointerHub.I.recenterToHead();
        if (!content) return;
        float[] q = new float[4];
        PoseHub.I.pose(q);
        Source s = SourceHub.I.current();
        if (s != null) s.recenter(Astro.forwardHeadingDeg(q));
    }

    private boolean stereoApplied;
    private long stereoAskedAt;

    /** Side-by-side mode on the glasses follows the current source. */
    private void syncStereo() {
        Source s = SourceHub.I.current();
        boolean want = Settings.stereoOutput == Settings.STEREO_FULL_SBS && s != null && s.wantsStereo();
        if (!(imu instanceof XrealOneImu)) return;
        XrealOneImu one = (XrealOneImu) imu;
        Boolean confirmed = one.stereoConfirmed;
        // Done when the glasses confirmed the wanted state; otherwise ask again, at most every 5 s.
        if (confirmed != null ? confirmed == want : (!want && !stereoApplied && stereoAskedAt == 0)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - stereoAskedAt < 5000) return;
        stereoAskedAt = now;
        if (one.setStereo(want)) stereoApplied = want;
    }

    /** Re-sends head-locked mode to the glasses (they fall back to a fixed virtual screen on 3D changes). */
    void assertFollow() {
        if (imu instanceof XrealOneImu) ((XrealOneImu) imu).assertFollow();
    }

    void applyShade() {
        if (imu instanceof XrealOneImu) ((XrealOneImu) imu).applyShade();
    }

    void outputChanged() { showOnGlasses(); }

    boolean hasCameraPermission() { return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED; }

    // --- glasses IMU ---------------------------------------------------------------------------

    /**
     * Test hooks for adb: am start -n .../.MainActivity --es source ws://host:port/?code=1234,
     * --ez click true, --ez recenter true, --ez preview true (glasses view on the phone, for development
     * without glasses), --ei pointer_mode 0|1, --ei margin_us N, --ei policy N, --ei stamp_us N, --ei msaa N.
     */
    private void applyDebugExtras(Intent i) {
        if (i == null) return;
        if (i.hasExtra("margin_us")) Settings.marginUs = i.getIntExtra("margin_us", Settings.marginUs);
        if (i.hasExtra("policy")) Settings.policy = i.getIntExtra("policy", Settings.policy);
        if (i.hasExtra("stamp_us")) Settings.stampUs = i.getIntExtra("stamp_us", Settings.stampUs);
        if (i.hasExtra("msaa")) Settings.msaa = i.getIntExtra("msaa", Settings.msaa);
        if (i.hasExtra("pointer_mode")) Settings.pointerMode = i.getIntExtra("pointer_mode", Settings.pointerMode);
        if (i.hasExtra("source")) {
            String s = i.getStringExtra("source");
            try {
                if ("sky".equals(s)) selectSky();
                else selectRemote(SourceAddress.parse(s));
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "bad source extra: " + e.getMessage());
            }
            uiView.showController();
        }
        if (i.hasExtra("rpc_cmd") && imu instanceof XrealOneImu) {
            String body = i.getStringExtra("rpc_body");
            try {
                ((XrealOneImu) imu).debugRpc(i.getIntExtra("rpc_cmd", 0), body != null ? body : "1800");
            } catch (RuntimeException e) {
                Log.w(TAG, "bad rpc_body");
            }
        }
        if (i.hasExtra("stream_margin")) Settings.streamMarginPct = Math.max(0, Math.min(100, i.getIntExtra("stream_margin", 0)));
        if (i.hasExtra("aim_rate")) Settings.aimRate = Math.max(0, Math.min(2, i.getIntExtra("aim_rate", 0)));
        if (i.hasExtra("aim_zone")) Settings.aimZonePct = i.getIntExtra("aim_zone", Settings.aimZonePct);
        if (i.hasExtra("decode_inline")) Settings.decodeInline = i.getBooleanExtra("decode_inline", false);
        if (i.hasExtra("stereo_output")) Settings.stereoOutput = Math.max(0, Math.min(2, i.getIntExtra("stereo_output", 0)));
        if (i.getBooleanExtra("preview", false)) uiView.showDebugPreview();
        if (i.getBooleanExtra("recenter", false)) recenter(true);
        if (i.getBooleanExtra("click", false)) PointerHub.I.click();
    }

    private void handleUsbIntent(Intent i) {
        applyDebugExtras(i);
        if (i == null || !UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) return;
        UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
        if (d != null && usb.hasPermission(d) && XrealProtocol.isAirFamily(d.getVendorId(), d.getProductId())) startImu(d);
        else scanUsb();
    }

    private void scanUsb() {
        usbInfo = "";
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (d.getVendorId() != XrealProtocol.VENDOR_ID) continue;
            StringBuilder c = new StringBuilder(String.format(Locale.ROOT, "3318:%04x if", d.getProductId()));
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface f = d.getInterface(i);
                c.append(String.format(Locale.ROOT, " %d/%02x", f.getId(), f.getInterfaceClass()));
            }
            usbInfo = c.toString();
            if (imu != null) return;
            if (!XrealProtocol.isAirFamily(d.getVendorId(), d.getProductId())) {
                imu = new XrealOneImu(getSystemService(ConnectivityManager.class), d.getDeviceId(), d.getProductId());
                imu.start();
                ui.postDelayed(this::recenter, 3000);
                return;
            }
            if (usb.hasPermission(d)) { startImu(d); return; }
            Intent pi = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
            usb.requestPermission(d, PendingIntent.getBroadcast(this, 0, pi, PendingIntent.FLAG_MUTABLE));
            PoseHub.I.glassesStatus = "waiting for USB permission";
            return;
        }
    }

    private void startImu(UsbDevice d) {
        if (imu != null) return;
        imu = new XrealImu(usb, d);
        imu.start();
        ui.postDelayed(this::recenter, 2500);
    }

    private void stopImu() {
        if (imu == null) return;
        imu.stop();
        imu = null;
        stereoApplied = false;
        PoseHub.I.stereoCapable = false;
        usbInfo = "";
        PoseHub.I.glassesStatus = "not connected";
    }

    private void recenter() {
        if (!PoseHub.I.glassesLive()) return;
        if (!PoseHub.I.compassLocked()) PoseHub.I.recenterGlasses();
        PointerHub.I.autoAlign();
    }

    // --- glasses display -------------------------------------------------------------------------

    private Display glassesDisplay() {
        Display[] ds = displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (ds.length > 0) return ds[0];
        for (Display d : displays.getDisplays()) if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        return null;
    }

    private void showOnGlasses() {
        Display d = glassesDisplay();
        if (d == null) { dismissPresentation(); return; }
        if (Settings.outputAsActivity || d.getState() != Display.STATE_ON) {
            dismissPresentation();
            ActivityOptions o = ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId());
            startActivity(new Intent(this, GlassesActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o.toBundle());
            return;
        }
        // A presentation closes itself when its display changes size (regular <-> side by side).
        if (presentation != null && !presentation.isShowing()) presentation = null;
        if (presentation != null && presentation.getDisplay().getDisplayId() == d.getDisplayId()) return;
        dismissPresentation();
        presentation = new GlassesPresentation(this, d);
        try {
            presentation.show();
        } catch (WindowManager.InvalidDisplayException e) {
            presentation = null;
        }
    }

    private void dismissPresentation() {
        if (presentation != null) presentation.dismiss();
        presentation = null;
    }

    @Override public void onDisplayAdded(int id) { showOnGlasses(); }

    @Override public void onDisplayRemoved(int id) {
        if (presentation != null && presentation.getDisplay().getDisplayId() == id) dismissPresentation();
    }

    @Override public void onDisplayChanged(int id) {
        Display d = glassesDisplay();
        if (d == null || d.getDisplayId() != id) return;
        if (presentation == null || !presentation.isShowing() || d.getState() != Display.STATE_ON) ui.postDelayed(this::showOnGlasses, 300);
    }

    // --- location ----------------------------------------------------------------------------------

    void requestLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
            return;
        }
        Location best = null;
        for (String p : locations.getProviders(true)) {
            try {
                Location l = locations.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (SecurityException ignored) { }
        }
        if (best != null) applyLocation(best, "last known");
        // One-shot current fix: fused (network-assisted) first, it answers indoors; GPS alone often never does.
        String[] providers = Build.VERSION.SDK_INT >= 31
                ? new String[] {LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER}
                : new String[] {LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER};
        for (String provider : providers) {
            try {
                if (!locations.isProviderEnabled(provider)) continue;
                locations.getCurrentLocation(provider, null, getMainExecutor(), l -> {
                    if (l != null && !"GPS".equals(Settings.locationSource)) applyLocation(l, provider);
                });
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        try {
            if (locations.isProviderEnabled(LocationManager.GPS_PROVIDER))
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, locationListener, Looper.getMainLooper());
        } catch (SecurityException | IllegalArgumentException ignored) { }
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == ControllerUi.CAMERA_REQUEST) { uiView.cameraPermissionResult(results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED); return; }
        for (int r : results) if (r == PackageManager.PERMISSION_GRANTED) { requestLocation(); return; }
    }

    /** Manual latitude/longitude: the phone may have no network location and no GPS fix indoors. */
    void editLocation() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 16, 48, 0);
        android.widget.EditText lat = new android.widget.EditText(this), lon = new android.widget.EditText(this);
        int type = android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED;
        lat.setInputType(type); lon.setInputType(type);
        lat.setHint("Latitude (north +, e.g. 48.14)"); lon.setHint("Longitude (east +, e.g. 11.58)");
        lat.setText(String.format(Locale.ROOT, "%.4f", Settings.lat));
        lon.setText(String.format(Locale.ROOT, "%.4f", Settings.lon));
        box.addView(lat); box.addView(lon);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Sky location")
                .setMessage("Used for the sky until a GPS fix arrives. Two decimals (about 1 km) is plenty.")
                .setView(box)
                .setPositiveButton("Set", (d, w) -> {
                    try {
                        double a = Double.parseDouble(lat.getText().toString().trim().replace(',', '.'));
                        double o = Double.parseDouble(lon.getText().toString().trim().replace(',', '.'));
                        if (Math.abs(a) > 90 || Math.abs(o) > 180) throw new NumberFormatException();
                        Settings.lat = a; Settings.lon = o; Settings.locationSource = "manual";
                        updateMagneticModel();
                        Settings.save(prefs);
                    } catch (NumberFormatException e) {
                        uiView.toast("Location not changed: latitude -90..90, longitude -180..180");
                    }
                })
                .setNeutralButton("Use GPS", (d, w) -> { Settings.locationSource = "waiting for GPS"; requestLocation(); })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Declination (magnetic vs true north) and the expected field at the observer, from Android's world model. */
    void updateMagneticModel() {
        android.hardware.GeomagneticField g = new android.hardware.GeomagneticField(
                (float) Settings.lat, (float) Settings.lon, 0f, System.currentTimeMillis());
        Settings.declinationDeg = g.getDeclination();
        Settings.expectedDipDeg = g.getInclination();
        Settings.expectedFieldUt = g.getFieldStrength() / 1000f;
    }

    private void applyLocation(Location l, String source) {
        Settings.lat = l.getLatitude();
        Settings.lon = l.getLongitude();
        updateMagneticModel();
        Settings.locationSource = source;
        Settings.save(prefs);
    }

    // --- diagnostics ---------------------------------------------------------------------------------

    boolean glassesShowing() { return presentation != null || Settings.outputAsActivity; }

    /** One-line state of the glasses for the controller screen. */
    String glassesSummary() {
        PoseHub hub = PoseHub.I;
        if (glassesDisplay() == null) return "Glasses not connected";
        if (!hub.glassesLive()) return (hub.glassesModel != null ? hub.glassesModel : "Glasses") + ": " + hub.glassesStatus;
        return (hub.glassesModel != null ? hub.glassesModel : "Glasses") + " · tracking";
    }

    String diagnostics() {
        PoseHub hub = PoseHub.I;
        float[] q = new float[4];
        PoseHub.Source src = hub.pose(q);
        Display d = glassesDisplay();
        Source s = SourceHub.I.current();
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "pose   %-8s heading %5.1f°  alt %+5.1f°%n", src, Astro.forwardHeadingDeg(q), Astro.forwardAltitudeDeg(q)));
        b.append(String.format(Locale.ROOT, "imu    %s%s%n", hub.glassesModel != null ? hub.glassesModel + ": " : "",
                hub.glassesStatus + (hub.glassesLive() ? String.format(Locale.ROOT, " @ %.0f Hz", hub.glassesRateHz) : "")));
        b.append(String.format(Locale.ROOT, "usb    %s  net %s%n", usbInfo.isEmpty() ? "no XREAL device" : usbInfo, linkLocalIfaces()));
        b.append(String.format(Locale.ROOT, "screen %s%n", d == null ? "no external display"
                : d.getName() + " " + d.getMode().getPhysicalWidth() + "x" + d.getMode().getPhysicalHeight()
                  + (presentation != null ? " (presentation)" : "")));
        b.append("calib  ").append(hub.calibrationInfo).append('\n');
        b.append("render ").append(hub.renderInfo).append("  smooth ").append(HeadSmoother.NAMES[Settings.smooth]).append('\n');
        b.append("glass  ").append(hub.glassesModeInfo).append("  shade ").append(hub.shadeInfo).append('\n');
        b.append(String.format(Locale.ROOT, "compas %s%s, declination %+.1f°%n", Settings.compassAuto ? "" : "(manual) ", hub.compassInfo, Settings.declinationDeg));
        b.append(String.format(Locale.ROOT, "source %s%s%n", s == null ? "-" : s.title(), s != null && s.status() != null ? " [" + s.status() + "]" : ""));
        if (s instanceof RemoteSource && !((RemoteSource) s).streamInfo.isEmpty()) b.append("stream ").append(((RemoteSource) s).streamInfo).append('\n');
        b.append(String.format(Locale.ROOT, "point  %s  heading %5.1f°  alt %+5.1f°%n", Settings.pointerMode == PointerHub.BEAM ? "beam" : "pad",
                PointerHub.I.yawDeg(), PointerHub.I.pitchDeg()));
        b.append(String.format(Locale.ROOT, "sky    %.2f, %.2f (%s)  fov ×%.2f  trim %.1f°  pred %d ms",
                Settings.lat, Settings.lon, Settings.locationSource, Settings.glassesFovScale, hub.pitchTrimDeg(), Settings.extraMs));
        return b.toString();
    }

    /** Interfaces holding a 169.254/16 address: the glasses' USB network shows up here when the kernel binds it. */
    private static String linkLocalIfaces() {
        StringBuilder b = new StringBuilder();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isLinkLocalAddress())
                        b.append(n.getName()).append('=').append(a.getHostAddress()).append(' ');
                }
            }
        } catch (Exception e) {
            return "?";
        }
        return b.length() == 0 ? "no 169.254 iface" : b.toString().trim();
    }
}

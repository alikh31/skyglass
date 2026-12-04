package io.github.alikh31.skyglass;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Shows the back camera in a TextureView and reports the first QR code it reads. */
final class QrScanner implements TextureView.SurfaceTextureListener {
    interface Callback {
        void onCode(String text);

        void onError(String message);
    }

    private final Context ctx;
    private final TextureView view;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MultiFormatReader reader = new MultiFormatReader();
    private HandlerThread thread;
    private Handler bg;
    private CameraDevice camera;
    private ImageReader images;
    private boolean done;
    private byte[] luma;

    QrScanner(Context ctx, TextureView view, Callback callback) {
        this.ctx = ctx;
        this.view = view;
        this.callback = callback;
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);
    }

    void start() {
        done = false;
        thread = new HandlerThread("qr-scan");
        thread.start();
        bg = new Handler(thread.getLooper());
        if (view.isAvailable()) open(view.getSurfaceTexture());
        else view.setSurfaceTextureListener(this);
    }

    void stop() {
        done = true;
        view.setSurfaceTextureListener(null);
        if (camera != null) camera.close();
        camera = null;
        if (images != null) images.close();
        images = null;
        if (thread != null) thread.quitSafely();
        thread = null;
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { open(st); }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }

    private void open(SurfaceTexture st) {
        CameraManager cm = ctx.getSystemService(CameraManager.class);
        try {
            String back = null;
            for (String id : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) { back = id; break; }
            }
            if (back == null) { fail("No back camera"); return; }
            StreamConfigurationMap map = cm.getCameraCharacteristics(back).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size size = new Size(640, 480);
            if (map != null) for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888))
                if (s.getWidth() * 3 == s.getHeight() * 4 && s.getWidth() <= 1440 && s.getWidth() > size.getWidth()) size = s;
            final Size chosen = size;
            st.setDefaultBufferSize(chosen.getWidth(), chosen.getHeight());
            images = ImageReader.newInstance(chosen.getWidth(), chosen.getHeight(), ImageFormat.YUV_420_888, 2);
            images.setOnImageAvailableListener(this::onImage, bg);
            cm.openCamera(back, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice dev) {
                    camera = dev;
                    try {
                        Surface preview = new Surface(st);
                        CaptureRequest.Builder req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        req.addTarget(preview);
                        req.addTarget(images.getSurface());
                        req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        dev.createCaptureSession(Arrays.asList(preview, images.getSurface()), new CameraCaptureSession.StateCallback() {
                            @Override public void onConfigured(CameraCaptureSession s) {
                                try {
                                    s.setRepeatingRequest(req.build(), null, bg);
                                } catch (CameraAccessException | IllegalStateException e) {
                                    fail("Camera preview failed");
                                }
                            }

                            @Override public void onConfigureFailed(CameraCaptureSession s) { fail("Camera could not start"); }
                        }, bg);
                    } catch (CameraAccessException | IllegalStateException e) {
                        fail("Camera could not start");
                    }
                }

                @Override public void onDisconnected(CameraDevice dev) { dev.close(); }

                @Override public void onError(CameraDevice dev, int error) { dev.close(); fail("Camera error " + error); }
            }, bg);
        } catch (CameraAccessException | SecurityException e) {
            fail("Camera not available: " + e.getMessage());
        }
    }

    private void onImage(ImageReader r) {
        try (Image img = r.acquireLatestImage()) {
            if (img == null || done) return;
            int w = img.getWidth(), h = img.getHeight();
            Image.Plane y = img.getPlanes()[0];
            ByteBuffer b = y.getBuffer();
            if (luma == null || luma.length != w * h) luma = new byte[w * h];
            int stride = y.getRowStride();
            for (int row = 0; row < h; row++) {
                b.position(row * stride);
                b.get(luma, row * w, Math.min(w, b.remaining()));
            }
            String text = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(
                    new PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false)))).getText();
            done = true;
            main.post(() -> callback.onCode(text));
        } catch (NotFoundException e) {
            reader.reset();
        } catch (RuntimeException e) {
            reader.reset();
        }
    }

    private void fail(String message) {
        if (done) return;
        done = true;
        main.post(() -> callback.onError(message));
    }
}

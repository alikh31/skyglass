package io.github.alikh31.skyglass;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hardware H.264 decoder for viewport streams. Frames arrive as Annex B access units, each with the pose it
 * was rendered for; they are decoded straight into the Surface of the glasses renderer's texture. The frame's
 * sequence number travels as the presentation time, so the renderer can find the pose of the picture it shows.
 */
final class VideoDecoder {
    private static final String TAG = "SkyGlass/Video";
    private final HandlerThread thread = new HandlerThread("video-decode");
    private final Handler handler;
    private final ConcurrentHashMap<Long, SourceProtocol.ViewFrame> headers = new ConcurrentHashMap<>();
    private final ArrayDeque<Object[]> pending = new ArrayDeque<>();
    private final ArrayDeque<Integer> freeInputs = new ArrayDeque<>();
    private MediaCodec codec;
    private Surface surface;
    private int width, height;
    private long seq;
    private boolean waitingForKey = true;
    volatile String error;

    VideoDecoder() {
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** The header of the frame with this SurfaceTexture timestamp (nanoseconds), or null. */
    SourceProtocol.ViewFrame header(long timestampNs) {
        long id = timestampNs / 1000;
        SourceProtocol.ViewFrame h = headers.get(id);
        if (h != null && headers.size() > 8) headers.keySet().removeIf(k -> k < id - 4);
        return h;
    }

    /** Where decoded pictures go; null while the renderer has no GL context. */
    void setSurface(Surface s) {
        handler.post(() -> {
            surface = s;
            release();
            waitingForKey = true;
        });
    }

    void queue(byte[] accessUnit, SourceProtocol.ViewFrame h) {
        handler.post(() -> {
            if (surface == null) return;
            if (waitingForKey) {
                if (!h.key) return;
                int[] size = H264.size(accessUnit);
                if (size == null) { error = "video stream has no parameter sets"; return; }
                if (codec == null || size[0] != width || size[1] != height) start(size[0], size[1]);
                if (codec == null) return;
                waitingForKey = false;
            }
            if (pending.size() > 6) {
                // The decoder is not keeping up: start again from the next key frame.
                pending.clear();
                waitingForKey = true;
                return;
            }
            pending.add(new Object[] {accessUnit, h});
            feed();
        });
    }

    private void start(int w, int h) {
        release();
        try {
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            f.setInteger(MediaFormat.KEY_PRIORITY, 0);
            f.setInteger(MediaFormat.KEY_OPERATING_RATE, 120);
            MediaCodec c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            c.setCallback(new MediaCodec.Callback() {
                @Override public void onInputBufferAvailable(MediaCodec mc, int index) {
                    if (mc != codec) return;
                    freeInputs.add(index);
                    feed();
                }

                @Override public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
                    if (mc != codec) return;
                    try {
                        mc.releaseOutputBuffer(index, info.presentationTimeUs * 1000);
                    } catch (IllegalStateException ignored) { }
                }

                @Override public void onError(MediaCodec mc, MediaCodec.CodecException e) {
                    Log.w(TAG, "decoder error: " + e.getDiagnosticInfo());
                    if (mc == codec) { release(); waitingForKey = true; }
                }

                @Override public void onOutputFormatChanged(MediaCodec mc, MediaFormat format) {
                    Log.i(TAG, "output format " + format);
                }
            }, handler);
            c.configure(f, surface, null, 0);
            c.start();
            codec = c;
            width = w;
            height = h;
            error = null;
            Log.i(TAG, "decoder " + c.getName() + " started for " + w + "x" + h);
        } catch (Exception e) {
            error = "this phone cannot decode " + w + "x" + h + " H.264 video (" + e.getMessage() + ")";
            Log.w(TAG, error);
            codec = null;
        }
    }

    private void feed() {
        while (codec != null && !pending.isEmpty() && !freeInputs.isEmpty()) {
            Object[] job = pending.poll();
            byte[] au = (byte[]) job[0];
            int index = freeInputs.poll();
            try {
                ByteBuffer in = codec.getInputBuffer(index);
                if (in == null || in.capacity() < au.length) { waitingForKey = true; pending.clear(); return; }
                in.clear();
                in.put(au);
                long id = ++seq;
                headers.put(id, (SourceProtocol.ViewFrame) job[1]);
                codec.queueInputBuffer(index, 0, au.length, id, 0);
            } catch (IllegalStateException e) {
                release();
                waitingForKey = true;
                return;
            }
        }
    }

    private void release() {
        MediaCodec c = codec;
        codec = null;
        freeInputs.clear();
        pending.clear();
        headers.clear();
        if (c != null) {
            try { c.stop(); } catch (IllegalStateException ignored) { }
            c.release();
        }
    }

    void close() {
        handler.post(this::release);
        thread.quitSafely();
    }
}

package io.github.alikh31.skyglass;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Messages of the remote source contract, version 1 (docs/SOURCE-CONTRACT.md). */
final class SourceProtocol {
    private SourceProtocol() {}

    static final int VERSION = 1;

    static String hello(String code, int width, int height, double fovH, double fovV, double refreshHz, boolean stereo) {
        try {
            return new JSONObject().put("type", "hello").put("protocol", VERSION).put("client", "skyglass")
                    .put("code", code)
                    .put("display", new JSONObject().put("width", width).put("height", height)
                            .put("fovH", round(fovH)).put("fovV", round(fovV)).put("refreshHz", round(refreshHz))
                            .put("stereo", stereo))
                    .put("accepts", new JSONArray().put("pano").put("viewport"))
                    .put("video", new JSONArray().put("h264")).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static String pointer(String event, double yaw, double pitch, Double u, Double v, boolean down) {
        try {
            JSONObject o = new JSONObject().put("type", "pointer").put("event", event)
                    .put("yaw", round(yaw)).put("pitch", round(pitch)).put("down", down);
            if (u != null && v != null) o.put("u", Math.round(u * 1e5) / 1e5).put("v", Math.round(v * 1e5) / 1e5);
            return o.toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static String input(float stickX, float stickY, int buttons) {
        try {
            JSONArray b = new JSONArray();
            if ((buttons & Source.BTN_A) != 0) b.put("a");
            if ((buttons & Source.BTN_B) != 0) b.put("b");
            if ((buttons & Source.BTN_GRIP) != 0) b.put("grip");
            if ((buttons & Source.BTN_MENU) != 0) b.put("menu");
            if ((buttons & Source.BTN_STICK) != 0) b.put("stick");
            return new JSONObject().put("type", "input")
                    .put("stick", new JSONArray().put(Math.round(stickX * 1000) / 1000.0).put(Math.round(stickY * 1000) / 1000.0))
                    .put("buttons", b).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** q: head orientation (w, x, y, z), camera axes (right, up, back) to world axes (east, north, up). */
    static String pose(long timeMs, float[] q, double yaw, double pitch, double roll) {
        try {
            JSONArray qa = new JSONArray();
            for (float v : q) qa.put(Math.round(v * 1e6) / 1e6);
            return new JSONObject().put("type", "pose").put("t", timeMs).put("q", qa)
                    .put("yaw", round(yaw)).put("pitch", round(pitch)).put("roll", round(roll)).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Asks a viewport source to render this horizontal angle (degrees); the source may ignore it. */
    static String prefer(double fovH) {
        try {
            return new JSONObject().put("type", "prefer").put("fovH", round(fovH)).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A rendered view announcement; the image bytes follow as the next binary message. */
    static final class ViewFrame {
        final float[] q = new float[4];
        /** The phone-clock time (ms) of the pose this frame was rendered for, echoed by the source; 0 if absent. */
        long t;
        /** Video frames: "h264"; stills: "jpeg" or "png". key: a video frame that can be decoded without earlier ones. */
        String format = "jpeg";
        boolean key;
        String stereo = "mono";
        int bytes;
        double fovH, fovV;

        static ViewFrame parse(JSONObject o) throws JSONException {
            if (!"rect".equals(o.optString("projection", "rect"))) throw new JSONException("unsupported projection");
            ViewFrame f = new ViewFrame();
            JSONArray qa = o.getJSONArray("q");
            double n = 0;
            for (int i = 0; i < 4; i++) { f.q[i] = (float) qa.getDouble(i); n += f.q[i] * f.q[i]; }
            if (qa.length() != 4 || n < 0.5 || n > 2) throw new JSONException("bad pose quaternion");
            for (int i = 0; i < 4; i++) f.q[i] /= (float) Math.sqrt(n);
            f.stereo = o.optString("stereo", "mono");
            if (!f.stereo.equals("mono") && !f.stereo.equals("top-bottom") && !f.stereo.equals("left-right"))
                throw new JSONException("unsupported stereo layout");
            f.bytes = o.getInt("bytes");
            f.t = o.optLong("t", 0);
            f.format = o.optString("format", "jpeg");
            f.key = o.optBoolean("key", false);
            f.fovH = Math.max(1, Math.min(170, o.getDouble("fovH")));
            f.fovV = Math.max(1, Math.min(170, o.getDouble("fovV")));
            return f;
        }
    }

    private static double round(double v) { return Math.round(v * 100) / 100.0; }

    /** A panorama announcement; the image bytes follow as the next binary message. */
    static final class Pano {
        static final int YAW_VIEW = 0, YAW_KEEP = 1, YAW_ABSOLUTE = 2;
        String id = "";
        /** mono, top-bottom (left eye on top) or left-right. */
        String stereo = "mono";
        int bytes;
        int yawMode = YAW_VIEW;
        double yawDeg;
        double fovH = 360, fovV = 180;

        static Pano parse(JSONObject o) throws JSONException {
            if (!"equirect".equals(o.optString("projection", "equirect"))) throw new JSONException("unsupported projection");
            Pano p = new Pano();
            p.id = o.optString("id", "");
            p.stereo = o.optString("stereo", "mono");
            if (!p.stereo.equals("mono") && !p.stereo.equals("top-bottom") && !p.stereo.equals("left-right"))
                throw new JSONException("unsupported stereo layout");
            p.bytes = o.getInt("bytes");
            Object yaw = o.opt("yaw");
            if (yaw instanceof Number) { p.yawMode = YAW_ABSOLUTE; p.yawDeg = ((Number) yaw).doubleValue(); }
            else if ("keep".equals(yaw)) p.yawMode = YAW_KEEP;
            p.fovH = clamp(o.optDouble("fovH", 360), 1, 360);
            p.fovV = clamp(o.optDouble("fovV", 180), 1, 180);
            return p;
        }

        private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

        /** Texture coordinates of a direction, or null if it is outside the image. yaw0 = heading of the image centre. */
        double[] uv(double headingDeg, double altDeg, double yaw0) {
            double lon = ((headingDeg - yaw0) % 360 + 540) % 360 - 180;
            double u = lon / fovH + 0.5, v = 0.5 - altDeg / fovV;
            return u < 0 || u > 1 || v < 0 || v > 1 ? null : new double[] {u, v};
        }
    }
}

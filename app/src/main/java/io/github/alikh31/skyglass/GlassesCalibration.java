package io.github.alikh31.skyglass;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Factory display calibration of the XREAL One / One Pro, read over the control port (TCP 52999, GET 0x271F).
 * Eyes are rendered as one mono view: intrinsics and eye rotation are the mean of left and right.
 */
final class GlassesCalibration {
    static final int CONTROL_PORT = 52999;
    static final int CMD_FACTORY_CONFIG = 0x271F;

    final int width, height;
    final double fx, fy, cx, cy;
    /** Mean eye rotation relative to the IMU, Hamilton (w, x, y, z), sensor frame (x right, y down, z forward). */
    final double[] eyeQ;

    /** Per eye (0 left, 1 right): fx, fy, cx, cy; and the eye's rotation relative to the IMU (w, x, y, z). */
    final double[][] eyeK, eyeQs;

    GlassesCalibration(int width, int height, double fx, double fy, double cx, double cy, double[] eyeQ) {
        this(width, height, fx, fy, cx, cy, eyeQ, new double[][] {{fx, fy, cx, cy}, {fx, fy, cx, cy}}, new double[][] {eyeQ, eyeQ});
    }

    GlassesCalibration(int width, int height, double fx, double fy, double cx, double cy, double[] eyeQ, double[][] eyeK, double[][] eyeQs) {
        this.width = width; this.height = height; this.fx = fx; this.fy = fy; this.cx = cx; this.cy = cy; this.eyeQ = eyeQ;
        this.eyeK = eyeK; this.eyeQs = eyeQs;
    }

    /** Rotation from the mean camera to one eye's camera, GL camera frame (w, x, y, z). */
    float[] eyeDelta(int eye) {
        double[] m = eyeQ, e = eyeQs[eye];
        float[] mc = {(float) m[0], (float) -m[1], (float) m[2], (float) m[3]};
        float[] ec = {(float) e[0], (float) e[1], (float) -e[2], (float) -e[3]};
        float[] out = new float[4];
        Astro.quatMul(mc, ec, out);
        return out;
    }

    /** Projection for one eye (0 left, 1 right); eye < 0 gives the mean of both. */
    void projection(float[] m, int w, int h, float near, float far, int eye) {
        if (eye < 0) { projection(m, w, h, near, far, fx, fy, cx, cy); return; }
        double[] k = eyeK[eye];
        projection(m, w, h, near, far, k[0], k[1], k[2], k[3]);
    }

    double verticalFovDeg() { return Math.toDegrees(2 * Math.atan(height / 2.0 / fy)); }

    double horizontalFovDeg() { return Math.toDegrees(2 * Math.atan(width / 2.0 / fx)); }

    /**
     * Rotation from the GL camera frame (x right, y up, looking along -z) to the body frame (Right-Up-Back) the
     * fusion uses. Both frames are the sensor/eye frames turned 180° about x, so the eye rotation is conjugated
     * by that turn: (w, x, y, z) -> (w, x, -y, -z).
     */
    float[] cameraToBody() {
        return new float[] {(float) eyeQ[0], (float) eyeQ[1], (float) -eyeQ[2], (float) -eyeQ[3]};
    }

    /**
     * Column-major GL projection matching the pinhole model u = fx·x/d + cx, v = fy·(-y)/d + cy (v down) on a
     * viewport of w×h pixels (scaled from the panel resolution).
     */
    void projection(float[] m, int w, int h, float near, float far) { projection(m, w, h, near, far, fx, fy, cx, cy); }

    private void projection(float[] m, int w, int h, float near, float far, double fx, double fy, double cx, double cy) {
        double sx = w / (double) width, sy = h / (double) height;
        double fxp = fx * sx, fyp = fy * sy, cxp = cx * sx, cyp = cy * sy;
        java.util.Arrays.fill(m, 0f);
        m[0] = (float) (2 * fxp / w);
        m[5] = (float) (2 * fyp / h);
        m[8] = (float) -(2 * cxp / w - 1);
        m[9] = (float) -(1 - 2 * cyp / h);
        m[10] = -(far + near) / (far - near);
        m[11] = -1f;
        m[14] = -2f * far * near / (far - near);
    }

    String describe() {
        double[] e = eyeQ;
        double pitch = Math.toDegrees(Math.atan2(2 * (e[2] * e[3] - e[0] * e[1]), 1 - 2 * (e[1] * e[1] + e[2] * e[2])));
        double yaw = Math.toDegrees(Math.atan2(2 * (e[1] * e[3] + e[0] * e[2]), 1 - 2 * (e[1] * e[1] + e[2] * e[2])));
        return String.format(java.util.Locale.ROOT, "factory: fov %.1f°x%.1f°, centre %+.0f,%+.0f px, eye vs IMU pitch %+.1f° yaw %+.1f°",
                horizontalFovDeg(), verticalFovDeg(), cx - width / 2.0, cy - height / 2.0, -pitch, yaw);
    }

    static GlassesCalibration fromJson(String json) throws JSONException {
        JSONObject d = new JSONObject(json).getJSONObject("display");
        JSONArray res = d.getJSONArray("resolution");
        double[] kl = doubles(d.getJSONArray("k_left_display")), kr = doubles(d.getJSONArray("k_right_display"));
        double[] ql = doubles(d.getJSONArray("target_q_left_display")), qr = doubles(d.getJSONArray("target_q_right_display"));
        double sign = ql[0] * qr[0] + ql[1] * qr[1] + ql[2] * qr[2] + ql[3] * qr[3] < 0 ? -1 : 1;
        double x = ql[0] + sign * qr[0], y = ql[1] + sign * qr[1], z = ql[2] + sign * qr[2], w = ql[3] + sign * qr[3];
        double n = Math.sqrt(w * w + x * x + y * y + z * z);
        return new GlassesCalibration(res.getInt(0), res.getInt(1),
                (kl[0] + kr[0]) / 2, (kl[4] + kr[4]) / 2, (kl[2] + kr[2]) / 2, (kl[5] + kr[5]) / 2,
                new double[] {w / n, x / n, y / n, z / n},
                new double[][] {{kl[0], kl[4], kl[2], kl[5]}, {kr[0], kr[4], kr[2], kr[5]}},
                new double[][] {{ql[3], ql[0], ql[1], ql[2]}, {sign * qr[3], sign * qr[0], sign * qr[1], sign * qr[2]}});
    }

    private static double[] doubles(JSONArray a) throws JSONException {
        double[] out = new double[a.length()];
        for (int i = 0; i < out.length; i++) out[i] = a.getDouble(i);
        return out;
    }

    /** GET request frame: magic = cmd (BE), length (BE), payload = txid BE with the MSB set | 18 00. */
    static byte[] getRequest(int cmd, int txid) {
        int tx = (txid & 0x7fffffff) | 0x80000000;
        return new byte[] {(byte) (cmd >> 8), (byte) cmd, 0, 0, 0, 6,
                (byte) (tx >>> 24), (byte) (tx >> 16), (byte) (tx >> 8), (byte) tx, 0x18, 0x00};
    }

    /** Sends GET 0x271F and returns the JSON from the reply (protobuf field 4 → field 2), skipping unsolicited frames. */
    static String fetchFactoryJson(InputStream in, OutputStream out) throws IOException {
        out.write(getRequest(CMD_FACTORY_CONFIG, 1));
        out.flush();
        DataInputStream din = new DataInputStream(in);
        for (int i = 0; i < 200; i++) {
            int magic = din.readUnsignedShort();
            int len = din.readInt();
            if (len < 0 || len > (8 << 20)) throw new IOException("bad control frame length " + len);
            byte[] p = new byte[len];
            din.readFully(p);
            if (magic != CMD_FACTORY_CONFIG || len < 4) continue;
            byte[] inner = protoBytes(p, 4, p.length, 4);
            byte[] value = inner == null ? null : protoBytes(inner, 0, inner.length, 2);
            if (value == null) throw new IOException("factory config reply without value");
            return new String(value, StandardCharsets.UTF_8);
        }
        throw new IOException("no factory config reply");
    }

    /** First length-delimited field with the given number in p[from, to), or null. */
    static byte[] protoBytes(byte[] p, int from, int to, int field) {
        int[] pos = {from};
        while (pos[0] < to) {
            long key = varint(p, pos, to);
            if (key < 0) return null;
            int f = (int) (key >>> 3), wire = (int) (key & 7);
            switch (wire) {
                case 0: if (varint(p, pos, to) < 0) return null; break;
                case 1: pos[0] += 8; break;
                case 5: pos[0] += 4; break;
                case 2: {
                    long n = varint(p, pos, to);
                    if (n < 0 || pos[0] + n > to) return null;
                    if (f == field) {
                        ByteArrayOutputStream b = new ByteArrayOutputStream((int) n);
                        b.write(p, pos[0], (int) n);
                        return b.toByteArray();
                    }
                    pos[0] += (int) n;
                    break;
                }
                default: return null;
            }
        }
        return null;
    }

    private static long varint(byte[] p, int[] pos, int to) {
        long v = 0;
        for (int shift = 0; shift < 64 && pos[0] < to; shift += 7) {
            int b = p[pos[0]++] & 0xff;
            v |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) return v;
        }
        return -1;
    }
}

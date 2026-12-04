package io.github.alikh31.skyglass;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;

/**
 * XREAL One / One Pro control RPC (TCP 52999), one connection per transaction. Frames are
 * {@code cmd u16 BE | length u32 BE | txid u32 BE (MSB set on requests) | protobuf body}. Commands and bodies
 * from GarfDev/xreal-one-control-panel (firmware 1.9.0), community reverse engineering.
 */
final class GlassesControl {
    interface Connector { Socket open() throws IOException; }

    static final int SET_SPATIAL_MODE = 0x282C, GET_SPATIAL_MODE = 0x28B5;
    static final int SET_STABILIZER = 0x28A7, GET_STABILIZER = 0x28A6;
    static final int SET_DIMMER = 0x2727;
    /** Display input mode: 0 regular (1920x1080, same image to both eyes), 1 side by side (3840x1080, left half to the left eye). */
    static final int SET_DISPLAY_MODE = 0x2822;
    /**
     * Which entry of the glasses' display table is announced to the phone. On the One Pro (Pilot 1.7.0) entry 5
     * is 3840x1080 at 60 Hz and the regular 1920x1080 display is entry 9; setting it makes the phone see the
     * new display within two seconds.
     */
    static final int GET_EDID = 0x275E, SET_EDID = 0x275F;
    static final int EDID_WIDE = 5, EDID_REGULAR_DEFAULT = 9;
    static final int GET_FOV_FACTOR = 0x289D, GET_DEPTH = 0x28A0;
    static final int MODE_ANCHOR = 0, MODE_FOLLOW = 1;
    static final String[] MODE_NAMES = {"anchor", "follow", "sideview", "ultrawide"};
    static final String[] SHADE_NAMES = {"light", "medium", "dark"};
    private static final byte[] GET_BODY = {0x18, 0x00};

    private final Connector connector;
    private int tx;

    GlassesControl(Connector connector) { this.connector = connector; }

    static byte[] frame(int cmd, int txid, byte[] body) {
        int tx = txid | 0x80000000, len = body.length + 4;
        byte[] f = new byte[10 + body.length];
        f[0] = (byte) (cmd >> 8); f[1] = (byte) cmd;
        f[2] = (byte) (len >>> 24); f[3] = (byte) (len >> 16); f[4] = (byte) (len >> 8); f[5] = (byte) len;
        f[6] = (byte) (tx >>> 24); f[7] = (byte) (tx >> 16); f[8] = (byte) (tx >> 8); f[9] = (byte) tx;
        System.arraycopy(body, 0, f, 10, body.length);
        return f;
    }

    static byte[] intBody(int v) {
        if (v < 0 || v > 127) throw new IllegalArgumentException("value " + v);
        return new byte[] {0x1a, 0x02, 0x08, (byte) v};
    }

    /** Sends one request and returns the reply body after the transaction id (unsolicited frames skipped). */
    synchronized byte[] transact(int cmd, byte[] body) throws IOException {
        tx = tx % 0x7ffffffe + 1;
        try (Socket s = connector.open()) {
            OutputStream out = s.getOutputStream();
            out.write(frame(cmd, tx, body));
            out.flush();
            return readReply(new DataInputStream(s.getInputStream()), cmd);
        }
    }

    static byte[] readReply(DataInputStream in, int cmd) throws IOException {
        for (int i = 0; i < 100; i++) {
            int magic = in.readUnsignedShort(), len = in.readInt();
            if (len < 0 || len > (8 << 20)) throw new IOException("bad control frame length " + len);
            byte[] p = new byte[len];
            in.readFully(p);
            if (magic != cmd) continue;
            if (len < 4) throw new IOException("short reply");
            byte[] b = new byte[len - 4];
            System.arraycopy(p, 4, b, 0, b.length);
            return b;
        }
        throw new IOException("no reply to 0x" + Integer.toHexString(cmd));
    }

    /** Nested property of a reply: field 4. Missing nested fields mean proto3 defaults (0 / false). */
    static byte[] property(byte[] body) throws IOException {
        byte[] p = GlassesCalibration.protoBytes(body, 0, body.length, 4);
        if (p == null) throw new IOException("unexpected reply");
        return p;
    }

    /** Integer reply: field 2 varint inside field 4 (absent = 0). */
    static int number(byte[] body) throws IOException {
        byte[] p = property(body);
        if (p.length == 0) return 0;
        if (p[0] != 0x10) throw new IOException("unexpected numeric reply");
        int v = 0;
        for (int i = 1, shift = 0; i < p.length && shift < 35; i++, shift += 7) {
            v |= (p[i] & 0x7f) << shift;
            if ((p[i] & 0x80) == 0) break;
        }
        return v;
    }

    /** Float reply: field 2 fixed32 inside field 4. */
    static float floatValue(byte[] body) throws IOException {
        byte[] p = property(body);
        if (p.length != 5 || p[0] != 0x15) throw new IOException("unexpected float reply");
        return XrealOneProtocol.f32(p, 1);
    }

    /** Set reply: empty property or field 1 = 0 is success. */
    static void checkSuccess(byte[] body) throws IOException {
        byte[] p = property(body);
        if (p.length == 0 || (p.length >= 2 && p[0] == 0x08 && p[1] == 0)) return;
        throw new IOException("glasses rejected command");
    }

    int get(int cmd) throws IOException { return number(transact(cmd, GET_BODY)); }

    float getFloat(int cmd) throws IOException { return floatValue(transact(cmd, GET_BODY)); }

    void set(int cmd, int value) throws IOException { checkSuccess(transact(cmd, intBody(value))); }
}

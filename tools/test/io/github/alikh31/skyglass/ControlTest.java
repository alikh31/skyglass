package io.github.alikh31.skyglass;

import java.io.*;
import java.net.*;
import java.util.*;

public class ControlTest {
    static int fails;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (!ok) fails++; }

    public static void main(String[] a) throws Exception {
        ServerSocket ss = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        int[] mode = {0};
        Thread srv = new Thread(() -> {
            while (true) try (Socket c = ss.accept()) {
                DataInputStream in = new DataInputStream(c.getInputStream());
                int cmd = in.readUnsignedShort(), len = in.readInt();
                byte[] p = new byte[len]; in.readFully(p);
                int tx = ((p[0] & 0xff) << 24) | ((p[1] & 0xff) << 16) | ((p[2] & 0xff) << 8) | (p[3] & 0xff);
                byte[] body = Arrays.copyOfRange(p, 4, p.length);
                seen.add(String.format("%04x tx%s %s", cmd, (tx & 0x80000000) != 0 ? "+msb" : "-msb", hex(body)));
                byte[] reply;
                if (cmd == 0x282C) { mode[0] = body[3]; reply = new byte[] {0x22, 0x00}; }
                else if (cmd == 0x28B5) reply = mode[0] == 0 ? new byte[] {0x22, 0x00} : new byte[] {0x22, 0x02, 0x10, (byte) mode[0]};
                else if (cmd == 0x289D) reply = new byte[] {0x22, 0x05, 0x15, 0x33, 0x33, 0x73, 0x3f};
                else if (cmd == 0x2727) reply = body[3] > 2 ? new byte[] {0x22, 0x02, 0x08, 0x05} : new byte[] {0x22, 0x02, 0x08, 0x00};
                else reply = new byte[] {0x22, 0x00};
                DataOutputStream out = new DataOutputStream(c.getOutputStream());
                out.writeShort(0x278A); out.writeInt(3); out.write(new byte[] {0x1a, 0x01, 0x00});   // unsolicited telemetry first
                out.writeShort(cmd); out.writeInt(4 + reply.length); out.writeInt(tx & 0x7fffffff); out.write(reply);
                out.flush();
            } catch (IOException e) { return; }
        });
        srv.setDaemon(true); srv.start();
        GlassesControl gc = new GlassesControl(() -> { Socket s = new Socket(); s.connect(ss.getLocalSocketAddress()); return s; });
        check("get mode anchor (empty = 0)", gc.get(GlassesControl.GET_SPATIAL_MODE) == 0, "");
        gc.set(GlassesControl.SET_SPATIAL_MODE, GlassesControl.MODE_FOLLOW);
        check("set follow then get = 1", gc.get(GlassesControl.GET_SPATIAL_MODE) == 1, "");
        check("float reply 0.95", Math.abs(gc.getFloat(GlassesControl.GET_FOV_FACTOR) - 0.95f) < 1e-6, "");
        gc.set(GlassesControl.SET_DIMMER, 2);
        boolean rejected = false;
        try { gc.set(GlassesControl.SET_DIMMER, 3); } catch (IOException e) { rejected = true; }
        check("rejection detected", rejected, "");
        check("request framing", seen.get(1).equals("282c tx+msb 1a020801") && seen.get(0).equals("28b5 tx+msb 1800"), seen.toString());
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails);
    }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
}

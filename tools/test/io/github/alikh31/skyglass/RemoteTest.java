package io.github.alikh31.skyglass;

import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** End to end against tools/source/test_source.py: handshake, hello/welcome, panorama, click round trip, wrong code. */
public class RemoteTest {
    static int fails;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (!ok) fails++; }

    public static void main(String[] a) throws Exception {
        SourceAddress ad = SourceAddress.parse("skyglass://192.168.1.20:8791/x?code=0042&name=My%20Room");
        check("address parse", ad.uri.toString().startsWith("ws://192.168.1.20:8791/x") && ad.code.equals("0042") && ad.name.equals("My Room"), ad.uri + " " + ad.name);
        check("bare host:port", SourceAddress.parse("10.0.0.5:9000").uri.toString().equals("ws://10.0.0.5:9000"), "");
        boolean bad = false; try { SourceAddress.parse("https://example.com/x"); } catch (IllegalArgumentException e) { bad = true; }
        check("rejects non-ws", bad, "");
        check("LAN check", SourceAddress.isLocalNetwork(InetAddress.getByName("192.168.1.20")) && SourceAddress.isLocalNetwork(InetAddress.getByName("10.1.2.3"))
                && !SourceAddress.isLocalNetwork(InetAddress.getByName("8.8.8.8")) && !SourceAddress.isLocalNetwork(InetAddress.getByName("172.32.0.1")), "");
        SourceProtocol.Pano geo = new SourceProtocol.Pano();
        double[] uv = geo.uv(100, 0, 10);
        check("uv mapping", Math.abs(uv[0] - 0.75) < 1e-9 && Math.abs(uv[1] - 0.5) < 1e-9 && Math.abs(geo.uv(350, 45, 10)[0] - (0.5 - 20 / 360.0)) < 1e-9, uv[0] + "," + uv[1]);

        int port; try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        Process srv = new ProcessBuilder("python3", "-I", a[0], "--port", "" + port, "--host", "127.0.0.1", "--code", "4821").redirectErrorStream(true).start();
        try {
            BufferedReader out = new BufferedReader(new InputStreamReader(srv.getInputStream()));
            out.readLine(); out.readLine();
            URI uri = new URI("ws://127.0.0.1:" + port + "/?code=4821");

            WsClient c = WsClient.connect(new Socket(), uri, 3000);
            c.sendText(SourceProtocol.hello("4821", 1920, 1080, 47.4, 27.4, 120, false));
            BlockingQueue<Object> q = new LinkedBlockingQueue<>();
            Thread t = new Thread(() -> { try { c.readLoop(new WsClient.Listener() {
                public void onText(String s) { q.add(s); } public void onBinary(byte[] b) { q.add(b); } }); } catch (IOException e) { q.add(e); } });
            t.setDaemon(true); t.start();
            JSONObject welcome = new JSONObject((String) q.poll(5, TimeUnit.SECONDS));
            check("welcome", "welcome".equals(welcome.optString("type")) && welcome.optInt("protocol") == 1 && "pano".equals(welcome.optString("kind")), welcome.toString());
            SourceProtocol.Pano p = SourceProtocol.Pano.parse(new JSONObject((String) q.poll(5, TimeUnit.SECONDS)));
            byte[] img = (byte[]) q.poll(5, TimeUnit.SECONDS);
            check("pano header + bytes", p.bytes == img.length && p.yawMode == SourceProtocol.Pano.YAW_VIEW && p.fovH == 360 && (img[1] == 'P' && img[2] == 'N' && img[3] == 'G'), p.bytes + " bytes");
            c.sendText(SourceProtocol.pointer("move", 30, 5, 0.58, 0.47, false));
            c.sendText(SourceProtocol.pointer("click", 30, 5, 0.58333, 0.47222, false));
            SourceProtocol.Pano p2 = SourceProtocol.Pano.parse(new JSONObject((String) q.poll(5, TimeUnit.SECONDS)));
            byte[] img2 = (byte[]) q.poll(5, TimeUnit.SECONDS);
            check("click -> updated pano, yaw keep", p2.yawMode == SourceProtocol.Pano.YAW_KEEP && img2.length == p2.bytes && !Arrays.equals(img, img2), img2.length + " bytes");
            c.close();

            WsClient w = WsClient.connect(new Socket(), uri, 3000);
            w.sendText(SourceProtocol.hello("0000", 1920, 1080, 47.4, 27.4, 120, false));
            List<String> got = new ArrayList<>();
            String reason = w.readLoop(new WsClient.Listener() { public void onText(String s) { got.add(s); } public void onBinary(byte[] b) { } });
            check("wrong code refused", got.size() == 1 && got.get(0).contains("wrong pairing code"), got + " / " + reason);
            w.close();
        } finally {
            srv.destroy();
        }
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails);
    }
}

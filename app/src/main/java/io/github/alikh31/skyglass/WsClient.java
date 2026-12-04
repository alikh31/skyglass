package io.github.alikh31.skyglass;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** Minimal RFC 6455 WebSocket client over a plain socket (ws://, no TLS): text, binary, ping/pong, close. */
final class WsClient implements Closeable {
    interface Listener {
        void onText(String text) throws IOException;

        void onBinary(byte[] data) throws IOException;
    }

    private static final int MAX_MESSAGE = 96 << 20;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();
    private volatile boolean closed;

    private WsClient(Socket socket, DataInputStream in, OutputStream out) {
        this.socket = socket;
        this.in = in;
        this.out = out;
    }

    /** Connects the given (unconnected) socket and performs the opening handshake. */
    static WsClient connect(Socket socket, URI uri, int timeoutMs) throws IOException {
        int port = uri.getPort() > 0 ? uri.getPort() : 80;
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(uri.getHost(), port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        String key = Base64.getEncoder().encodeToString(nonce);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
        String request = "GET " + path + " HTTP/1.1\r\nHost: " + uri.getHost() + ":" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
                + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(request.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
        String status = readLine(in);
        if (status == null || !status.contains(" 101")) throw new IOException("not a WebSocket endpoint: " + status);
        String accept = null;
        for (String line; (line = readLine(in)) != null && !line.isEmpty(); ) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("Sec-WebSocket-Accept")) accept = line.substring(c + 1).trim();
        }
        if (!expectedAccept(key).equals(accept)) throw new IOException("bad WebSocket accept key");
        socket.setSoTimeout(0);
        return new WsClient(socket, in, out);
    }

    static String expectedAccept(String key) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-1").digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(sha);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String readLine(DataInputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.read()) >= 0; ) {
            if (c == '\n') return b.toString("US-ASCII").replace("\r", "");
            b.write(c);
            if (b.size() > 8192) throw new IOException("header line too long");
        }
        return null;
    }

    void sendText(String text) throws IOException { send(0x1, text.getBytes(StandardCharsets.UTF_8)); }

    void sendBinary(byte[] data) throws IOException { send(0x2, data); }

    private void send(int opcode, byte[] payload) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream(payload.length + 14);
        f.write(0x80 | opcode);
        int n = payload.length;
        if (n < 126) f.write(0x80 | n);
        else if (n < 65536) { f.write(0x80 | 126); f.write(n >> 8); f.write(n); }
        else { f.write(0x80 | 127); for (int s = 56; s >= 0; s -= 8) f.write((int) ((long) n >> s)); }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        f.write(mask, 0, 4);
        for (int i = 0; i < n; i++) f.write(payload[i] ^ mask[i & 3]);
        synchronized (out) {
            f.writeTo(out);
            out.flush();
        }
    }

    /** Blocks delivering messages until the peer closes or the connection fails. Returns the close reason. */
    String readLoop(Listener l) throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int messageOp = 0;
        while (true) {
            int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte();
            boolean fin = (b0 & 0x80) != 0, masked = (b1 & 0x80) != 0;
            int op = b0 & 0x0f;
            long len = b1 & 0x7f;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();
            if (len < 0 || len + message.size() > MAX_MESSAGE) throw new IOException("message too large");
            byte[] mask = new byte[4];
            if (masked) in.readFully(mask);
            byte[] p = new byte[(int) len];
            in.readFully(p);
            if (masked) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
            switch (op) {
                case 0x8:
                    try { send(0x8, new byte[0]); } catch (IOException ignored) { }
                    return p.length > 2 ? new String(p, 2, p.length - 2, StandardCharsets.UTF_8) : "closed";
                case 0x9: send(0xA, p); continue;
                case 0xA: continue;
                case 0x0: break;
                case 0x1: case 0x2: messageOp = op; message.reset(); break;
                default: throw new IOException("unknown opcode " + op);
            }
            message.write(p, 0, p.length);
            if (!fin) continue;
            if (messageOp == 0x1) l.onText(message.toString("UTF-8"));
            else l.onBinary(message.toByteArray());
            message.reset();
        }
    }

    boolean isClosed() { return closed; }

    @Override public void close() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
    }
}

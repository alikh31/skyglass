#!/usr/bin/env python3
"""Test source for the Sky Glass remote contract v1 (docs/SOURCE-CONTRACT.md). Standard library only.

Two modes:

  pano (default)  a 360 degree test panorama (a labelled grid, or --image FILE.jpg/.png). A pointer click
                  draws a marker at the clicked spot and pushes the updated image.
  viewport        a small 3D scene (spheres, wire cubes, floor grid) rendered in stereo for the head pose the
                  glasses report, wider than their field of view. A click recolours the sphere pointed at.
                  Needs Pillow.

    python3 test_source.py --port 8791 --code 4821
    python3 test_source.py --mode viewport --port 8792 --code 4821
"""
import argparse, io, math, time, base64, hashlib, json, os, random, socket, socketserver, struct, sys, threading, urllib.parse, zlib

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
W, H = 2048, 1024

FONT = {  # 5x7
    "0": "01110 10001 10011 10101 11001 10001 01110", "1": "00100 01100 00100 00100 00100 00100 01110",
    "2": "01110 10001 00001 00010 00100 01000 11111", "3": "11110 00001 00001 01110 00001 00001 11110",
    "4": "00010 00110 01010 10010 11111 00010 00010", "5": "11111 10000 11110 00001 00001 10001 01110",
    "6": "00110 01000 10000 11110 10001 10001 01110", "7": "11111 00001 00010 00100 01000 01000 01000",
    "8": "01110 10001 10001 01110 10001 10001 01110", "9": "01110 10001 10001 01111 00001 00010 01100",
    "N": "10001 11001 10101 10011 10001 10001 10001", "E": "11111 10000 10000 11110 10000 10000 11111",
    "S": "01111 10000 10000 01110 00001 00001 11110", "W": "10001 10001 10001 10101 10101 11011 10001",
    "-": "00000 00000 00000 11111 00000 00000 00000", "+": "00000 00100 00100 11111 00100 00100 00000",
}


class Canvas:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.rows = [bytearray(w * 3) for _ in range(h)]

    def px(self, x, y, c):
        if 0 <= y < self.h:
            x %= self.w
            self.rows[y][x * 3:x * 3 + 3] = bytes(c)

    def hline(self, y, c, x0=0, x1=None):
        if 0 <= y < self.h:
            x1 = self.w if x1 is None else x1
            self.rows[y][x0 * 3:x1 * 3] = bytes(c) * (x1 - x0)

    def vline(self, x, c, y0=0, y1=None):
        for y in range(y0, self.h if y1 is None else y1):
            self.px(x, y, c)

    def disc(self, cx, cy, r, c):
        for dy in range(-r, r + 1):
            half = int((r * r - dy * dy) ** 0.5)
            for dx in range(-half, half + 1):
                self.px(cx + dx, cy + dy, c)

    def text(self, x, y, s, c, scale=4):
        for ch in s:
            glyph = FONT.get(ch)
            if glyph:
                for gy, row in enumerate(glyph.split()):
                    for gx, bit in enumerate(row):
                        if bit == "1":
                            for sy in range(scale):
                                for sx in range(scale):
                                    self.px(x + gx * scale + sx, y + gy * scale + sy, c)
            x += 6 * scale

    def png(self):
        raw = b"".join(b"\x00" + bytes(r) for r in self.rows)

        def chunk(tag, data):
            return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)
        return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", self.w, self.h, 8, 2, 0, 0, 0))
                + chunk(b"IDAT", zlib.compress(raw, 1)) + chunk(b"IEND", b""))


def grid(w=W, h=H):
    """Equirect grid: image centre = heading 0 at the horizon. Lines every 15 degrees, labels every 30."""
    c = Canvas(w, h)
    for lat in range(-75, 90, 15):
        y = int((0.5 - lat / 180) * h)
        col = (0, 200, 90) if lat == 0 else (0, 70, 45)
        for t in range(3 if lat == 0 else 1):
            c.hline(y + t, col)
    for lon in range(-180, 180, 15):
        x = int((lon / 360 + 0.5) * w)
        col = (70, 110, 255) if lon % 90 == 0 else (25, 40, 110)
        for t in range(3 if lon % 90 == 0 else 1):
            c.vline(x + t, col, h // 12, h - h // 12)
    names = {0: "N", 90: "E", 180: "S", 270: "W"}
    for lon in range(-180, 180, 30):
        x = int((lon / 360 + 0.5) * w)
        label = names.get(lon % 360, str(lon % 360))
        c.text(x + 10, h // 2 + 12, label, (255, 230, 120) if lon % 90 == 0 else (200, 200, 200), 5 if lon % 90 == 0 else 3)
    for lat in (-60, -30, 30, 60):
        y = int((0.5 - lat / 180) * h)
        for lon in range(-180, 180, 90):
            c.text(int((lon / 360 + 0.5) * w) + 10, y + 8, ("+" if lat > 0 else "-") + str(abs(lat)), (150, 220, 170), 3)
    return c


def quat_axes(q):
    """Camera right, up and forward in world axes (east, north, up) for q = (w, x, y, z)."""
    w, x, y, z = q
    right = (1 - 2 * (y * y + z * z), 2 * (x * y + w * z), 2 * (x * z - w * y))
    up = (2 * (x * y - w * z), 1 - 2 * (x * x + z * z), 2 * (y * z + w * x))
    back = (2 * (x * z + w * y), 2 * (y * z - w * x), 1 - 2 * (x * x + y * y))
    return right, up, tuple(-c for c in back)


class Scene:
    """World: x east, y north, z up, metres; the head is at the origin."""
    W, H, FOV_H, IPD, NEAR, FLOOR = 1280, 800, 70.0, 0.064, 0.15, -1.4
    PALETTE = [(255, 90, 90), (90, 200, 255), (255, 210, 80), (120, 255, 150), (220, 130, 255), (255, 150, 60)]

    def __init__(self):
        self.tx = math.tan(math.radians(self.FOV_H / 2))
        self.ty = self.tx * self.H / self.W
        self.fov_v = math.degrees(2 * math.atan(self.ty))
        self.spheres = []
        for i in range(12):
            h, d = math.radians(i * 30), (1.5, 2.5, 4.0, 6.0)[i % 4]
            self.spheres.append({"c": [d * math.sin(h), d * math.cos(h), (0.0, 0.45, -0.35)[i % 3]], "r": 0.16 + 0.05 * (i % 4), "col": i % 6})
        self.orbit = {"c": [0, 2.2, 0.9], "r": 0.12, "col": 2}
        self.spheres.append(self.orbit)
        self.lines = []
        for i in range(-8, 9):
            for j in range(-8, 8):
                self.lines.append(((i, j, self.FLOOR), (i, j + 1, self.FLOOR), (0, 70, 60)))
                self.lines.append(((j, i, self.FLOOR), (j + 1, i, self.FLOOR), (0, 70, 60)))
        for k, hdg in enumerate((45, 135, 225, 315)):
            h, s = math.radians(hdg), 0.35
            cx, cy, cz = 3 * math.sin(h), 3 * math.cos(h), 0.2
            v = [(cx + a * s, cy + b * s, cz + c * s) for a in (-1, 1) for b in (-1, 1) for c in (-1, 1)]
            for a in range(8):
                for b in range(a + 1, 8):
                    if bin(a ^ b).count("1") == 1:
                        self.lines.append((v[a], v[b], (255, 255, 255) if k == 0 else (140, 170, 255)))

    def animate(self, t):
        a = t * 0.6
        self.orbit["c"] = [2.2 * math.sin(a), 2.2 * math.cos(a), 0.9 + 0.2 * math.sin(a * 3)]

    def click(self, yaw, pitch):
        y, p = math.radians(yaw), math.radians(pitch)
        d = (math.cos(p) * math.sin(y), math.cos(p) * math.cos(y), math.sin(p))
        best, hit = 0, None
        for i, s in enumerate(self.spheres):
            c = s["c"]
            dist = math.sqrt(sum(v * v for v in c))
            if dist < 1e-6:
                continue
            cosang = sum(a * b for a, b in zip(c, d)) / dist
            if cosang > math.cos(math.asin(min(1, s["r"] / dist)) + math.radians(1.5)) and cosang > best:
                best, hit = cosang, i
        if hit is not None:
            self.spheres[hit]["col"] = (self.spheres[hit]["col"] + 1) % len(self.PALETTE)
        return hit

    def render(self, q):
        from PIL import Image, ImageDraw
        right, up, fwd = quat_axes(q)
        out = Image.new("RGB", (self.W * 2, self.H))
        for eye in (0, 1):
            img = Image.new("RGB", (self.W, self.H))
            dr = ImageDraw.Draw(img)
            o = tuple((eye - 0.5) * self.IPD * c for c in right)

            def cam(p):
                v = (p[0] - o[0], p[1] - o[1], p[2] - o[2])
                return (sum(a * b for a, b in zip(v, right)), sum(a * b for a, b in zip(v, up)), sum(a * b for a, b in zip(v, fwd)))

            def px(c):
                return ((c[0] / c[2] / self.tx * 0.5 + 0.5) * self.W, (0.5 - c[1] / c[2] / self.ty * 0.5) * self.H)

            for a, b, col in self.lines:
                ca, cb = cam(a), cam(b)
                if ca[2] < self.NEAR and cb[2] < self.NEAR:
                    continue
                if ca[2] < self.NEAR or cb[2] < self.NEAR:
                    if ca[2] < self.NEAR:
                        ca, cb = cb, ca
                    k = (ca[2] - self.NEAR) / (ca[2] - cb[2])
                    cb = tuple(ca[i] + (cb[i] - ca[i]) * k for i in range(3))
                pa, pb = px(ca), px(cb)
                if max(abs(pa[0]), abs(pa[1]), abs(pb[0]), abs(pb[1])) < 20000:
                    dr.line([pa, pb], fill=col, width=3)
            for s in sorted(self.spheres, key=lambda s: -cam(s["c"])[2]):
                c = cam(s["c"])
                if c[2] < self.NEAR + s["r"]:
                    continue
                x, y = px(c)
                r = s["r"] / c[2] / self.tx * self.W / 2
                col = self.PALETTE[s["col"]]
                dr.ellipse([x - r, y - r, x + r, y + r], fill=tuple(int(v * 0.55) for v in col))
                dr.ellipse([x - r * 0.8, y - r * 0.85, x + r * 0.55, y + r * 0.5], fill=tuple(int(v * 0.8) for v in col))
                dr.ellipse([x - r * 0.55, y - r * 0.65, x + r * 0.05, y - r * 0.1], fill=col)
            out.paste(img, (eye * self.W, 0))
        buf = io.BytesIO()
        out.save(buf, "JPEG", quality=88)
        return buf.getvalue()


def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.168.255.255", 9))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


class Handler(socketserver.BaseRequestHandler):
    def send(self, opcode, payload):
        n = len(payload)
        head = bytes([0x80 | opcode]) + (bytes([n]) if n < 126 else struct.pack(">BH", 126, n) if n < 65536 else struct.pack(">BQ", 127, n))
        with self.lock:
            self.request.sendall(head + payload)

    def send_json(self, obj):
        self.send(1, json.dumps(obj).encode())

    def recv_exact(self, n):
        buf = b""
        while len(buf) < n:
            part = self.request.recv(n - len(buf))
            if not part:
                raise ConnectionError("closed")
            buf += part
        return buf

    def recv_message(self):
        data, op0 = b"", 0
        while True:
            b0, b1 = self.recv_exact(2)
            op, n = b0 & 0x0f, b1 & 0x7f
            if n == 126:
                n = struct.unpack(">H", self.recv_exact(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self.recv_exact(8))[0]
            mask = self.recv_exact(4) if b1 & 0x80 else b"\0\0\0\0"
            p = bytes(b ^ mask[i & 3] for i, b in enumerate(self.recv_exact(n)))
            if op == 8:
                return None, None
            if op == 9:
                self.send(10, p)
                continue
            if op == 10:
                continue
            if op:
                op0 = op
            data += p
            if b0 & 0x80:
                return op0, data

    def push_pano(self, yaw):
        cfg = self.server.cfg
        if cfg.image:
            data = self.server.image_bytes
        else:
            data = self.canvas.png()
        self.send_json({"type": "pano", "id": "test-%d" % self.seq, "projection": "equirect", "stereo": "mono",
                        "format": "png", "bytes": len(data), "yaw": yaw, "fovH": 360, "fovV": 180})
        self.send(2, data)
        self.seq += 1

    def handle(self):
        self.lock, self.seq = threading.Lock(), 0
        cfg = self.server.cfg
        head = b""
        while b"\r\n\r\n" not in head:
            part = self.request.recv(4096)
            if not part:
                return
            head += part
        lines = head.decode("latin1").split("\r\n")
        target = lines[0].split(" ")[1]
        headers = {l.split(":", 1)[0].strip().lower(): l.split(":", 1)[1].strip() for l in lines[1:] if ":" in l}
        key = headers.get("sec-websocket-key")
        if not key:
            self.request.sendall(b"HTTP/1.1 400 Bad Request\r\n\r\nSky Glass test source: WebSocket only\n")
            return
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        self.request.sendall(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                              "Sec-WebSocket-Accept: %s\r\n\r\n" % accept).encode())
        peer = "%s:%d" % self.client_address
        try:
            op, data = self.recv_message()
            hello = json.loads(data) if op == 1 else {}
            if hello.get("type") != "hello" or hello.get("protocol") != 1:
                self.send_json({"type": "error", "reason": "expected hello with protocol 1"})
                return
            if str(hello.get("code", "")) != cfg.code:
                print("[%s] refused: wrong pairing code" % peer, flush=True)
                self.send_json({"type": "error", "reason": "wrong pairing code"})
                self.send(8, b"")
                return
            print("[%s] hello display=%s" % (peer, json.dumps(hello.get("display"))), flush=True)
            if cfg.mode == "viewport":
                self.serve_viewport(peer)
                return
            self.send_json({"type": "welcome", "protocol": 1, "name": cfg.name, "kind": "pano", "poseHz": cfg.pose_hz})
            self.canvas = None if cfg.image else grid()
            self.push_pano("view")
            poses = 0
            while True:
                op, data = self.recv_message()
                if op is None:
                    break
                if op != 1:
                    continue
                m = json.loads(data)
                if m.get("type") == "pointer" and m.get("event") == "click" and "u" in m and self.canvas:
                    x, y = int(m["u"] * W), int(m["v"] * H)
                    print("[%s] click yaw=%.1f pitch=%.1f -> marker at %d,%d" % (peer, m["yaw"], m["pitch"], x, y), flush=True)
                    self.canvas.disc(x, y, 14, (255, 60, 200))
                    self.canvas.disc(x, y, 6, (255, 255, 255))
                    self.push_pano("keep")
                elif m.get("type") == "pose":
                    poses += 1
                    if poses % max(1, int(cfg.pose_hz) * 2) == 1:
                        print("[%s] pose yaw=%.1f pitch=%.1f roll=%.1f" % (peer, m["yaw"], m["pitch"], m["roll"]), flush=True)
        except (ConnectionError, OSError, ValueError, KeyError) as e:
            print("[%s] ended: %s" % (peer, e), flush=True)
        else:
            print("[%s] closed" % peer, flush=True)


    def serve_viewport(self, peer):
        cfg, scene = self.server.cfg, Scene()
        state = {"q": None, "t": 0, "open": True}
        self.send_json({"type": "welcome", "protocol": 1, "name": cfg.name, "kind": "viewport", "poseHz": 30})

        def reader():
            try:
                while True:
                    op, data = self.recv_message()
                    if op is None:
                        break
                    if op != 1:
                        continue
                    m = json.loads(data)
                    if m.get("type") == "pose" and len(m.get("q", [])) == 4:
                        state["q"], state["t"] = [float(v) for v in m["q"]], m.get("t", 0)
                    elif m.get("type") == "pointer" and m.get("event") == "click":
                        hit = scene.click(m["yaw"], m["pitch"])
                        print("[%s] click yaw=%.1f pitch=%.1f -> %s" % (peer, m["yaw"], m["pitch"], "sphere %d" % hit if hit is not None else "nothing"), flush=True)
            except (ConnectionError, OSError, ValueError, KeyError) as e:
                print("[%s] ended: %s" % (peer, e), flush=True)
            state["open"] = False

        threading.Thread(target=reader, daemon=True).start()
        start, frames, spent, period = time.time(), 0, 0.0, 1.0 / cfg.fps
        try:
            while state["open"]:
                t0 = time.time()
                q, tp = state["q"], state["t"]
                if q is None:
                    time.sleep(0.02)
                    continue
                scene.animate(t0 - start)
                data = scene.render(q)
                self.send_json({"type": "frame", "projection": "rect", "stereo": "left-right", "format": "jpeg", "bytes": len(data),
                                "q": q, "t": tp, "fovH": scene.FOV_H, "fovV": round(scene.fov_v, 3)})
                self.send(2, data)
                frames += 1
                spent += time.time() - t0
                if frames % 200 == 1:
                    print("[%s] frame %d: %d bytes, render+send %.1f ms" % (peer, frames, len(data), 1000 * spent / frames), flush=True)
                time.sleep(max(0.0, period - (time.time() - t0)))
        except (ConnectionError, OSError) as e:
            print("[%s] ended: %s" % (peer, e), flush=True)
        print("[%s] closed after %d frames" % (peer, frames), flush=True)


class Server(socketserver.ThreadingMixIn, socketserver.TCPServer):
    allow_reuse_address = True
    daemon_threads = True


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--mode", choices=("pano", "viewport"), default="pano")
    ap.add_argument("--fps", type=float, default=30, help="viewport mode: frames per second")
    ap.add_argument("--port", type=int, default=8791)
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--code", default="%04d" % random.randint(0, 9999), help="pairing code (default: random)")
    ap.add_argument("--name")
    ap.add_argument("--image", help="equirectangular JPEG/PNG to serve instead of the grid")
    ap.add_argument("--pose-hz", type=float, default=0, help="ask the glasses for head pose at this rate")
    cfg = ap.parse_args()
    cfg.name = cfg.name or ("Stereo scene" if cfg.mode == "viewport" else "Test grid")
    srv = Server((cfg.host, cfg.port), Handler)
    srv.cfg = cfg
    if cfg.image:
        srv.image_bytes = open(cfg.image, "rb").read()
    url = "ws://%s:%d/?%s" % (lan_ip(), srv.server_address[1], urllib.parse.urlencode({"code": cfg.code, "name": cfg.name}, quote_via=urllib.parse.quote))
    print("Sky Glass test source listening. Address (type it in the app or put it in a QR code):\n  " + url, flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

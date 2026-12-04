#!/usr/bin/env python3
"""Stand-in for the phone: connects to a Sky Glass source, sends head poses, and reports what comes back.

    python3 probe_client.py ws://127.0.0.1:8793/?code=1234 --seconds 6 --dump out.h264 [--click 0,0]
"""
import argparse, base64, hashlib, json, math, os, socket, struct, sys, threading, time, urllib.parse

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("url")
    ap.add_argument("--seconds", type=float, default=6)
    ap.add_argument("--dump")
    ap.add_argument("--click", help="yaw,pitch in degrees: send one click after 2 s")
    ap.add_argument("--yaw", type=float, default=0, help="centre heading of the slow head sweep")
    ap.add_argument("--step", action="store_true", help="hold still, jump 20 degrees every 2 s (to check pose labels against pictures)")
    ap.add_argument("--labels", help="write each frame's labelled yaw to this file")
    a = ap.parse_args()
    u = urllib.parse.urlparse(a.url)
    code = urllib.parse.parse_qs(u.query).get("code", [""])[0]
    s = socket.create_connection((u.hostname, u.port), timeout=5)
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    key = base64.b64encode(os.urandom(16)).decode()
    s.sendall(("GET / HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n" % key).encode())
    head = b""
    while b"\r\n\r\n" not in head:
        head += s.recv(1)
    want = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
    print("handshake:", "ok" if want in head.decode() else "BAD ACCEPT KEY")
    lock = threading.Lock()

    def send(obj):
        p = json.dumps(obj).encode()
        mask = os.urandom(4)
        n = len(p)
        h = bytes([0x81]) + (bytes([0x80 | n]) if n < 126 else bytes([0x80 | 126]) + struct.pack(">H", n))
        with lock:
            s.sendall(h + mask + bytes(b ^ mask[i & 3] for i, b in enumerate(p)))

    def recv_exact(n):
        b = bytearray()
        while len(b) < n:
            part = s.recv(min(1 << 20, n - len(b)))
            if not part:
                raise ConnectionError("closed")
            b += part
        return bytes(b)

    def recv():
        b0, b1 = recv_exact(2)
        n = b1 & 0x7f
        if n == 126:
            n = struct.unpack(">H", recv_exact(2))[0]
        elif n == 127:
            n = struct.unpack(">Q", recv_exact(8))[0]
        return b0 & 0x0f, recv_exact(n)

    send({"type": "hello", "protocol": 1, "client": "probe", "code": code,
          "display": {"width": 1920, "height": 1080, "fovH": 47.4, "fovV": 27.4, "refreshHz": 120, "stereo": True},
          "accepts": ["pano", "viewport"], "video": ["h264"]})
    op, data = recv()
    welcome = json.loads(data)
    print("welcome:", welcome)
    if welcome.get("type") != "welcome":
        return 1
    stop = False
    t0 = time.time()

    def poses():
        hz = welcome.get("poseHz") or 60
        clicked = False
        while not stop:
            t = time.time() - t0
            yaw = math.radians(a.yaw + (20 * (int(t / 2) % 2) if a.step else 25 * math.sin(t * 0.8)))
            # level head turned by yaw (clockwise from north): rotation about world up by -yaw, then tilt to level
            cz, sz, c, sn = math.cos(-yaw / 2), math.sin(-yaw / 2), math.cos(math.pi / 4), math.sin(math.pi / 4)
            q = [cz * c, cz * sn, sz * sn, sz * c]
            send({"type": "pose", "t": int(time.time() * 1000), "q": q, "yaw": math.degrees(yaw), "pitch": 0, "roll": 0})
            if a.click and not clicked and t > 2:
                y, p = [float(v) for v in a.click.split(",")]
                send({"type": "pointer", "event": "click", "yaw": y, "pitch": p, "down": False})
                clicked = True
            time.sleep(1.0 / hz)

    threading.Thread(target=poses, daemon=True).start()
    out = open(a.dump, "wb") if a.dump else None
    labels = open(a.labels, "w") if a.labels else None
    frames = keys = total = 0
    ages, sizes, first, header = [], [], None, None
    s.settimeout(5)
    try:
        while time.time() - t0 < a.seconds:
            op, data = recv()
            if op == 1:
                header = json.loads(data)
            elif op == 2 and header and header.get("type") == "frame":
                if first is None:
                    first = time.time() - t0
                    print("first frame after %.2f s: %s" % (first, {k: header[k] for k in ("format", "stereo", "key", "fovH", "fovV", "bytes")}))
                frames += 1
                if labels:
                    w, x, y, z = header["q"]
                    labels.write("%.2f\n" % math.degrees(math.atan2(-2 * (x * z + w * y), -2 * (y * z - w * x))))
                keys += 1 if header.get("key") else 0
                total += len(data)
                sizes.append(len(data))
                if header.get("t"):
                    ages.append(time.time() * 1000 - header["t"])
                if out:
                    out.write(data)
                header = None
    except (socket.timeout, ConnectionError) as e:
        print("stream stopped:", e)
    stop = True
    if labels:
        labels.close()
    if out:
        out.close()
    dur = time.time() - t0 - (first or 0)
    if frames:
        ages.sort()
        print("frames %d (%d key) in %.1f s = %.1f frames/s, %.1f Mbit/s, frame size median %d bytes" % (
            frames, keys, dur, frames / dur, total * 8 / dur / 1e6, sorted(sizes)[len(sizes) // 2]))
        if ages:
            print("pose-to-received delay: median %.0f ms, 95%% %.0f ms, worst %.0f ms" % (ages[len(ages) // 2], ages[int(len(ages) * 0.95)], ages[-1]))
    else:
        print("no frames received")
    return 0


if __name__ == "__main__":
    sys.exit(main())

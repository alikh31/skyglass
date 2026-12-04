#!/usr/bin/env python3
"""Measures a viewport source's pose-to-picture delay from the pictures themselves.

Acts as the phone: holds the head still, turns it by STEP degrees every 2 s, and looks for the first video
frame whose picture changed. Needs ffmpeg (to decode) and a source that sends H.264.

    python3 latency_probe.py 'ws://HOST:PORT/?code=....' [--steps 6] [--angle 25]

Prints the delay from sending the new pose to receiving the first changed picture, and how the source
labelled that picture (its q/t), which should be the new pose if the source labels frames correctly.
"""
import argparse, base64, hashlib, json, math, os, socket, struct, subprocess, sys, tempfile, threading, time, urllib.parse

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
W, H = 96, 54


def quat(yaw_deg):
    yaw = math.radians(yaw_deg)
    cz, sz, c, sn = math.cos(-yaw / 2), math.sin(-yaw / 2), math.cos(math.pi / 4), math.sin(math.pi / 4)
    return [cz * c, cz * sn, sz * sn, sz * c]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("url")
    ap.add_argument("--steps", type=int, default=6)
    ap.add_argument("--angle", type=float, default=25)
    a = ap.parse_args()
    u = urllib.parse.urlparse(a.url)
    code = urllib.parse.parse_qs(u.query).get("code", [""])[0]
    s = socket.create_connection((u.hostname, u.port), timeout=5)
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    key = base64.b64encode(os.urandom(16)).decode()
    s.sendall(("GET / HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: %s\r\n"
               "Sec-WebSocket-Version: 13\r\n\r\n" % key).encode())
    head = b""
    while b"\r\n\r\n" not in head:
        head += s.recv(1)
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

    send({"type": "hello", "protocol": 1, "client": "latency-probe", "code": code,
          "display": {"width": 1920, "height": 1080, "fovH": 47.4, "fovV": 27.4, "refreshHz": 120, "stereo": True},
          "accepts": ["viewport"], "video": ["h264"]})
    op, data = recv()
    welcome = json.loads(data)
    if welcome.get("type") != "welcome":
        print("refused:", welcome)
        return 1
    hz = welcome.get("poseHz") or 60
    total = 2.0 * (a.steps + 1) + 1
    t0 = time.time()
    steps = []  # (time the new pose was first sent, pose index)
    stop = False

    def poses():
        last = None
        while not stop:
            now = time.time()
            k = int((now - t0) / 2)
            if k != last:
                steps.append((now, k))
                last = k
            send({"type": "pose", "t": int(now * 1000), "q": quat(a.angle * (k % 2)), "yaw": a.angle * (k % 2), "pitch": 0, "roll": 0})
            time.sleep(1.0 / hz)

    threading.Thread(target=poses, daemon=True).start()
    frames = []  # (arrival time, label t ms, label q)
    tmp = tempfile.NamedTemporaryFile(suffix=".h264", delete=False)
    pending = None
    s.settimeout(5)
    try:
        while time.time() - t0 < total:
            op, data = recv()
            if op == 1:
                m = json.loads(data)
                pending = m if m.get("type") == "frame" else None
            elif op == 2 and pending is not None:
                if not frames and not pending.get("key"):
                    pending = None
                    continue  # the decoder needs to start on a key frame
                frames.append((time.time(), pending.get("t", 0), pending.get("q")))
                tmp.write(data)
                pending = None
    except (socket.timeout, ConnectionError) as e:
        print("stream ended:", e)
    stop = True
    tmp.close()
    if len(frames) < 30:
        print("too few frames:", len(frames))
        return 1
    raw = subprocess.run(["ffmpeg", "-loglevel", "error", "-fflags", "+genpts", "-f", "h264", "-i", tmp.name, "-vf",
                          "crop=iw/2:ih:0:0,scale=%d:%d,format=gray" % (W, H), "-vsync", "passthrough", "-f", "rawvideo", "-"],
                         capture_output=True).stdout
    os.unlink(tmp.name)
    n = len(raw) // (W * H)
    if n != len(frames):
        print("note: decoded %d of %d frames" % (n, len(frames)))
    n = min(n, len(frames))
    pics = [raw[i * W * H:(i + 1) * W * H] for i in range(n)]

    def diff(x, y):
        return sum(abs(p - q) for p, q in zip(x, y)) / (W * H)

    span = (frames[n - 1][0] - frames[0][0]) or 1
    print("%d frames in %.1f s = %.1f frames/s" % (n, span, (n - 1) / span))
    delays, label_ok, early = [], 0, 0
    for t_step, k in steps[1:]:
        before = [i for i in range(n) if t_step - 0.5 < frames[i][0] < t_step]
        after = [i for i in range(n) if frames[i][0] >= t_step]
        if len(before) < 5 or len(after) < 30:
            continue
        ref = pics[before[-1]]
        noise = max(diff(pics[i], ref) for i in before[-5:]) + 1.0
        settled = pics[after[min(len(after) - 1, 45)]]
        if diff(settled, ref) < noise * 3:
            print("step at %.1f s: the picture did not change (%.1f vs noise %.1f)" % (t_step - t0, diff(settled, ref), noise))
            continue
        hit = next((i for i in after if diff(pics[i], ref) > max(noise * 3, diff(settled, ref) * 0.5)), None)
        if hit is None:
            continue
        d = (frames[hit][0] - t_step) * 1000
        want = quat(a.angle * (k % 2))
        q = frames[hit][2] or [0, 0, 0, 0]
        same = abs(sum(x * y for x, y in zip(q, want))) > 0.9995
        label_ok += same
        # a picture that still shows the old view must not carry the new pose's label
        prev = frames[hit - 1][2] or [0, 0, 0, 0]
        early += abs(sum(x * y for x, y in zip(prev, want))) > 0.9995
        delays.append(d)
        print("step at %.1f s: first changed picture after %.0f ms, labelled with the %s pose (label age %d ms)"
              % (t_step - t0, d, "NEW" if same else "OLD", frames[hit][0] * 1000 - frames[hit][1]))
    if delays:
        delays.sort()
        print("pose-to-picture delay: median %.0f ms (min %.0f, max %.0f) over %d steps; first changed picture labelled correctly in %d; "
              "labelled one frame too early in %d" % (delays[len(delays) // 2], delays[0], delays[-1], len(delays), label_ok, early))
    else:
        print("no usable steps")
    return 0


if __name__ == "__main__":
    sys.exit(main())

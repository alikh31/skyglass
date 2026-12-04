using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using Unity.Collections;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.HighDefinition;
using UnityEngine.SceneManagement;
using Debug = UnityEngine.Debug;

/// A Sky Glass remote source (docs/SOURCE-CONTRACT.md, kind "viewport", format "h264"): renders the scene in
/// stereo for the head pose the glasses report, encodes it on the GPU (ffmpeg h264_nvenc) and streams it.
///
///   skysource.x86_64 -batchmode -port 8793 -code 1234 -scene 1 [-eyeWidth 1920 -eyeHeight 1088 -fps 60
///                    -fov 64 -bitrate 40 -ffmpeg /usr/bin/ffmpeg -name "Unity gallery"]
public class SkySourceServer : MonoBehaviour
{
    int port = 8793, eyeW = 1920, eyeH = 1088, fps = 60, bitrateMbps = 40, sceneId = 1;
    float fovH = 64f;
    string code = "0000", title, ffmpegPath = "ffmpeg";
    const float Ipd = 0.064f;

    [Serializable] class Msg { public string type; public int protocol; public string code; public string @event; public float yaw, pitch, fovH; public float[] q; public long t; }
    struct Pose { public float w, x, y, z, fov; public long t; }

    Transform rig;
    /// The loaded scene's own camera gives the viewpoint; its heading becomes the contract's north.
    Transform sceneCamera;
    float sceneYaw;
    int settleFrames;
    readonly Camera[] eyes = new Camera[2];
    RenderTexture rt;
    readonly object poseLock = new object();
    Pose latest; bool havePose; Pose renderPose; bool renderPoseValid; int requestedFrame = -1;
    readonly ConcurrentQueue<Action> mainThread = new ConcurrentQueue<Action>();

    Process ffmpeg;
    Stream encIn;
    BlockingCollection<KeyValuePair<byte[], Pose>> toEncoder;
    /// Pose of each frame handed to the encoder, by frame number. The encoder's output carries the frame's time,
    /// which gives the number back, so a frame the encoder drops cannot shift the labels.
    readonly ConcurrentDictionary<long, Pose> poseByFrame = new ConcurrentDictionary<long, Pose>();
    long framesIn;
    readonly ConcurrentBag<byte[]> pool = new ConcurrentBag<byte[]>();
    volatile Client client;
    volatile bool quitting;
    long statFrames, statBytes, statDropped; float statAt;

    void Awake()
    {
        var a = Environment.GetCommandLineArgs();
        for (int i = 0; i < a.Length - 1; i++)
        {
            string v = a[i + 1];
            switch (a[i])
            {
                case "-port": port = int.Parse(v); break;
                case "-code": code = v; break;
                case "-scene": sceneId = int.Parse(v); break;
                case "-eyeWidth": eyeW = int.Parse(v); break;
                case "-eyeHeight": eyeH = int.Parse(v); break;
                case "-fps": fps = int.Parse(v); break;
                case "-fov": fovH = float.Parse(v, CultureInfo.InvariantCulture); break;
                case "-bitrate": bitrateMbps = int.Parse(v); break;
                case "-ffmpeg": ffmpegPath = v; break;
                case "-name": title = v; break;
            }
        }
        if (title == null) title = "Unity samples";
        Application.targetFrameRate = fps;
        // Without a window there is no swap chain, and touching vsync crashes the player.
        if (!Application.isBatchMode) QualitySettings.vSyncCount = 0;
        Application.runInBackground = true;

        rt = new RenderTexture(eyeW * 2, eyeH, 24, RenderTextureFormat.ARGB32, RenderTextureReadWrite.sRGB);
        rt.Create();
        DontDestroyOnLoad(gameObject);
        // Above every scene's own settings: no motion blur (the head pose jumps between frames).
        var vol = gameObject.AddComponent<Volume>();
        vol.isGlobal = true;
        vol.priority = 1000;
        vol.sharedProfile = ScriptableObject.CreateInstance<VolumeProfile>();
        vol.sharedProfile.Add<MotionBlur>(false).intensity.Override(0f);
        rig = new GameObject("Rig").transform;
        DontDestroyOnLoad(rig.gameObject);
        rig.position = new Vector3(0, 1.6f, 0);
        float fovV = 2f * Mathf.Atan(Mathf.Tan(fovH * Mathf.Deg2Rad / 2f) * eyeH / eyeW) * Mathf.Rad2Deg;
        for (int eye = 0; eye < 2; eye++)
        {
            var go = new GameObject(eye == 0 ? "Left" : "Right");
            go.transform.SetParent(rig, false);
            go.transform.localPosition = new Vector3((eye - 0.5f) * Ipd, 0, 0);
            var cam = go.AddComponent<Camera>();
            cam.fieldOfView = fovV;
            cam.aspect = (float)eyeW / eyeH;
            cam.nearClipPlane = 0.1f;
            cam.farClipPlane = 400f;
            cam.targetTexture = rt;
            cam.rect = new Rect(eye * 0.5f, 0, 0.5f, 1);
            // Rendered by hand in LateUpdate: a player without a window does not render cameras by itself.
            cam.enabled = false;
            eyes[eye] = cam;
            var hd = go.AddComponent<HDAdditionalCameraData>();
            // No temporal effects: the head pose jumps between frames and each eye is rendered by hand, so anything
            // that blends with earlier frames (temporal anti-aliasing, motion blur) smears and hatches edges.
            hd.antialiasing = HDAdditionalCameraData.AntialiasingMode.SubpixelMorphologicalAntiAliasing;
            hd.SMAAQuality = HDAdditionalCameraData.SMAAQualityLevel.High;
            hd.customRenderingSettings = true;
            hd.renderingPathCustomFrameSettingsOverrideMask.mask[(uint)FrameSettingsField.Water] = true;
            hd.renderingPathCustomFrameSettings.SetEnabled(FrameSettingsField.Water, true);
        }
        SceneManager.sceneLoaded += OnSceneLoaded;
        new Thread(Listen) { IsBackground = true, Name = "ws-listen" }.Start();
        Debug.Log($"SKYSOURCE listening port {port} scene {sceneId} \"{title}\" {eyeW}x{eyeH} per eye, fov {fovH}x{fovV:F1}, {fps} fps, {bitrateMbps} Mbit/s, gpu {SystemInfo.graphicsDeviceName} ({SystemInfo.graphicsDeviceType})");
    }

    void Start() { LoadScene(sceneId); }

    void LoadScene(int id)
    {
        sceneId = Mathf.Clamp(id, 1, SceneMenu.Files.Length);
        SceneMenu.Hide();
        SceneManager.LoadScene(SceneMenu.Files[sceneId - 1]);
    }

    void OnSceneLoaded(Scene scene, LoadSceneMode mode)
    {
        sceneCamera = null;
        foreach (var c in FindObjectsByType<Camera>(FindObjectsSortMode.None))
        {
            if (c == eyes[0] || c == eyes[1] || c.targetTexture != null) continue;
            if (sceneCamera == null || c.CompareTag("MainCamera")) sceneCamera = c.transform;
        }
        settleFrames = 10;
        Debug.Log("SKYSOURCE scene " + scene.name + " loaded, viewpoint from " + (sceneCamera != null ? sceneCamera.name : "nothing (default)"));
    }

    void Update()
    {
        while (mainThread.TryDequeue(out var act)) act();
        if (settleFrames > 0)
        {
            // The scene's camera may be placed by its own scripts during the first frames.
            settleFrames--;
            if (sceneCamera != null) { rig.position = sceneCamera.position; sceneYaw = sceneCamera.eulerAngles.y; }
            else { rig.position = new Vector3(0, 1.6f, 0); sceneYaw = 0; }
        }
        lock (poseLock)
        {
            renderPoseValid = havePose && client != null;
            renderPose = latest;
            renderPose.fov = fovH;
        }
        if (renderPoseValid) rig.rotation = Quaternion.Euler(0, sceneYaw, 0) * ToUnity(renderPose);
        if (Time.unscaledTime - statAt > 5f && client != null)
        {
            float dt = Time.unscaledTime - statAt;
            if (statAt > 0) Debug.Log($"SKYSOURCE {statFrames / dt:F0} frames/s sent, {statBytes * 8 / dt / 1e6:F1} Mbit/s, {statDropped} dropped before encoding, unity {1f / Time.smoothDeltaTime:F0} fps");
            statAt = Time.unscaledTime; statFrames = 0; statBytes = 0; statDropped = 0;
        }
    }

    /// Head orientation (camera right/up/back to world east/north/up) to a Unity rotation (x east, y up, z north).
    static Quaternion ToUnity(Pose p)
    {
        float w = p.w, x = p.x, y = p.y, z = p.z;
        var up = new Vector3(2 * (x * y - w * z), 2 * (y * z + w * x), 1 - 2 * (x * x + z * z));
        var back = new Vector3(2 * (x * z + w * y), 1 - 2 * (x * x + y * y), 2 * (y * z - w * x));
        return Quaternion.LookRotation(-back, up);
    }

    float FovV(float h) { return 2f * Mathf.Atan(Mathf.Tan(h * Mathf.Deg2Rad / 2f) * eyeH / eyeW) * Mathf.Rad2Deg; }

    /// The viewer asks for a wider or narrower picture (it knows its display, latency and zone size).
    void SetFov(float h)
    {
        fovH = Mathf.Clamp(h, 50f, 110f);
        foreach (var cam in eyes) cam.fieldOfView = FovV(fovH);
        Debug.Log($"SKYSOURCE view angle now {fovH:F0}x{FovV(fovH):F1}");
    }

    void LateUpdate()
    {
        if (!renderPoseValid || toEncoder == null) return;
        eyes[0].Render();
        eyes[1].Render();
        Pose pose = renderPose;
        var req = AsyncGPUReadback.Request(rt, 0, TextureFormat.RGBA32);
        req.WaitForCompletion();
        if (req.hasError) return;
        NativeArray<byte> data = req.GetData<byte>();
        if (!pool.TryTake(out var buf) || buf.Length != data.Length) buf = new byte[data.Length];
        data.CopyTo(buf);
        if (!toEncoder.TryAdd(new KeyValuePair<byte[], Pose>(buf, pose))) { pool.Add(buf); statDropped++; }
    }

    // --- encoder ---------------------------------------------------------------------------------

    void StartEncoder()
    {
        StopEncoder();
        poseByFrame.Clear();
        framesIn = 0;
        int w = eyeW * 2;
        string args = "-loglevel error -fflags nobuffer -f rawvideo -pix_fmt rgba -video_size " + w + "x" + eyeH + " -framerate " + fps
            + " -i pipe:0 -vf vflip,format=rgb0 -c:v h264_nvenc -preset p2 -tune ull -zerolatency 1 -rc cbr -b:v " + bitrateMbps + "M -maxrate "
            + bitrateMbps + "M -bufsize " + Math.Max(1, bitrateMbps / 4) + "M -g " + fps * 2 + " -bf 0 -color_range tv -colorspace bt709"
            + " -f flv -flvflags no_duration_filesize -flush_packets 1 pipe:1";
        var psi = new ProcessStartInfo(ffmpegPath, args)
        {
            UseShellExecute = false, RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true, CreateNoWindow = true,
        };
        ffmpeg = Process.Start(psi);
        encIn = ffmpeg.StandardInput.BaseStream;
        var queue = new BlockingCollection<KeyValuePair<byte[], Pose>>(2);
        toEncoder = queue;
        var proc = ffmpeg;
        new Thread(() => WriteLoop(queue, encIn)) { IsBackground = true, Name = "enc-write" }.Start();
        new Thread(() => ReadLoop(proc)) { IsBackground = true, Name = "enc-read" }.Start();
        new Thread(() => { string l; while ((l = proc.StandardError.ReadLine()) != null) Debug.Log("FFMPEG " + l); }) { IsBackground = true }.Start();
        Debug.Log("SKYSOURCE encoder started: " + ffmpegPath + " " + args);
    }

    void StopEncoder()
    {
        var q = toEncoder; toEncoder = null;
        if (q != null) q.CompleteAdding();
        var p = ffmpeg; ffmpeg = null;
        if (p != null) try { if (!p.HasExited) p.Kill(); } catch (Exception) { }
    }

    void WriteLoop(BlockingCollection<KeyValuePair<byte[], Pose>> queue, Stream stdin)
    {
        try
        {
            foreach (var item in queue.GetConsumingEnumerable())
            {
                poseByFrame[framesIn++] = item.Value;
                stdin.Write(item.Key, 0, item.Key.Length);
                stdin.Flush();
                pool.Add(item.Key);
            }
        }
        catch (Exception e) { if (!quitting) Debug.Log("SKYSOURCE encoder input ended: " + e.Message); }
    }

    /// Reads ffmpeg's FLV output: each video tag is one encoded frame with an explicit length.
    void ReadLoop(Process proc)
    {
        try
        {
            var s = proc.StandardOutput.BaseStream;
            var head = new byte[13];
            ReadFully(s, head, 13);
            byte[] config = null;
            var tag = new byte[11];
            var ms = new MemoryStream();
            byte[] start = { 0, 0, 0, 1 };
            while (true)
            {
                ReadFully(s, tag, 11);
                int size = (tag[1] << 16) | (tag[2] << 8) | tag[3];
                var d = new byte[size + 4];
                ReadFully(s, d, size + 4);
                if (tag[0] != 9 || size < 5 || (d[0] & 0x0f) != 7) continue;
                ms.SetLength(0);
                if (d[1] == 0)
                {
                    int i = 5 + 5, nSps = d[i++] & 0x1f;
                    for (int k = 0; k < nSps; k++) { int n = (d[i] << 8) | d[i + 1]; i += 2; ms.Write(start, 0, 4); ms.Write(d, i, n); i += n; }
                    int nPps = d[i++];
                    for (int k = 0; k < nPps; k++) { int n = (d[i] << 8) | d[i + 1]; i += 2; ms.Write(start, 0, 4); ms.Write(d, i, n); i += n; }
                    config = ms.ToArray();
                    continue;
                }
                if (d[1] != 1) continue;
                bool key = (d[0] >> 4) == 1;
                if (key && config != null) ms.Write(config, 0, config.Length);
                for (int i = 5; i + 4 <= size; )
                {
                    int n = (d[i] << 24) | (d[i + 1] << 16) | (d[i + 2] << 8) | d[i + 3]; i += 4;
                    ms.Write(start, 0, 4); ms.Write(d, i, n); i += n;
                }
                long tagMs = (tag[4] << 16) | (tag[5] << 8) | tag[6] | ((long)tag[7] << 24);
                long number = (long)Math.Round(tagMs * fps / 1000.0);
                if (!poseByFrame.TryRemove(number, out var pose)) continue;
                if (number % 120 == 0) foreach (var k in poseByFrame.Keys) if (k < number - 30) poseByFrame.TryRemove(k, out _);
                var c = client;
                if (c == null) continue;
                var bytes = ms.ToArray();
                string json = string.Format(CultureInfo.InvariantCulture,
                    // The closing brace is appended after Format: "{8:F3}}}" would be read as the format "F3}".
                    "{{\"type\":\"frame\",\"projection\":\"rect\",\"stereo\":\"left-right\",\"format\":\"h264\",\"key\":{0},\"bytes\":{1},\"q\":[{2:F6},{3:F6},{4:F6},{5:F6}],\"t\":{6},\"fovH\":{7:F3},\"fovV\":{8:F3}",
                    key ? "true" : "false", bytes.Length, pose.w, pose.x, pose.y, pose.z, pose.t, pose.fov,
                    FovV(pose.fov)) + "}";
                c.SendPair(json, bytes);
                Interlocked.Increment(ref statFrames);
                Interlocked.Add(ref statBytes, bytes.Length);
            }
        }
        catch (Exception e) { if (!quitting) Debug.Log("SKYSOURCE encoder output ended: " + e.Message); }
    }

    static void ReadFully(Stream s, byte[] b, int n)
    {
        int off = 0;
        while (off < n)
        {
            int r = s.Read(b, off, n - off);
            if (r <= 0) throw new EndOfStreamException("encoder closed");
            off += r;
        }
    }

    // --- WebSocket server ------------------------------------------------------------------------

    void Listen()
    {
        var listener = new TcpListener(IPAddress.Any, port);
        listener.Start();
        while (!quitting)
        {
            try
            {
                var tcp = listener.AcceptTcpClient();
                tcp.NoDelay = true;
                var c = new Client(tcp);
                new Thread(() => Serve(c)) { IsBackground = true, Name = "ws-client" }.Start();
            }
            catch (Exception e) { if (!quitting) Debug.Log("SKYSOURCE accept failed: " + e.Message); }
        }
    }

    void Serve(Client c)
    {
        string peer = c.Peer;
        try
        {
            if (!c.Handshake()) return;
            string text = c.ReadText();
            var hello = text == null ? null : JsonUtility.FromJson<Msg>(text);
            if (hello == null || hello.type != "hello" || hello.protocol != 1) { c.SendText("{\"type\":\"error\",\"reason\":\"expected hello with protocol 1\"}"); return; }
            if (hello.code != code)
            {
                Debug.Log("SKYSOURCE [" + peer + "] refused: wrong pairing code");
                c.SendText("{\"type\":\"error\",\"reason\":\"wrong pairing code\"}");
                return;
            }
            Debug.Log("SKYSOURCE [" + peer + "] hello accepted");
            c.SendText("{\"type\":\"welcome\",\"protocol\":1,\"name\":\"" + title.Replace("\"", "'") + "\",\"kind\":\"viewport\",\"poseHz\":" + Math.Min(120, fps * 2) + "}");
            var old = client;
            client = c;
            if (old != null) old.Close();
            mainThread.Enqueue(StartEncoder);
            while ((text = c.ReadText()) != null)
            {
                var m = JsonUtility.FromJson<Msg>(text);
                if (m == null) continue;
                if (m.type == "pose" && m.q != null && m.q.Length == 4)
                    lock (poseLock) { latest = new Pose { w = m.q[0], x = m.q[1], y = m.q[2], z = m.q[3], t = m.t }; havePose = true; }
                else if (m.type == "prefer" && m.fovH > 0)
                {
                    float want = m.fovH;
                    mainThread.Enqueue(() => SetFov(want));
                }
                else if (m.type == "pointer" && m.@event == "click")
                {
                    float yaw = m.yaw, pitch = m.pitch;
                    mainThread.Enqueue(() => Click(peer, yaw, pitch));
                }
            }
            Debug.Log("SKYSOURCE [" + peer + "] closed");
        }
        catch (Exception e) { Debug.Log("SKYSOURCE [" + peer + "] ended: " + e.Message); }
        finally
        {
            c.Close();
            if (client == c) { client = null; mainThread.Enqueue(StopEncoder); }
        }
    }

    /// A click on a menu tile changes the scene; any other click opens or closes the menu at that heading.
    void Click(string peer, float yawDeg, float pitchDeg)
    {
        float y = (yawDeg + sceneYaw) * Mathf.Deg2Rad, p = pitchDeg * Mathf.Deg2Rad;
        var dir = new Vector3(Mathf.Cos(p) * Mathf.Sin(y), Mathf.Sin(p), Mathf.Cos(p) * Mathf.Cos(y));
        string what = null;
        foreach (var hit in Physics.RaycastAll(rig.position, dir, 6f))
        {
            if (!hit.collider.name.StartsWith("Menu:")) continue;
            int id = int.Parse(hit.collider.name.Substring(5));
            what = "scene " + id + " " + SceneMenu.Names[id - 1];
            LoadScene(id);
            break;
        }
        if (what == null)
        {
            if (SceneMenu.Visible) { SceneMenu.Hide(); what = "menu closed"; }
            else { SceneMenu.Show(rig.position, yawDeg + sceneYaw, sceneId); what = "menu opened"; }
        }
        Debug.Log($"SKYSOURCE [{peer}] click yaw={yawDeg:F1} pitch={pitchDeg:F1} -> {what}");
    }

    void OnApplicationQuit()
    {
        quitting = true;
        StopEncoder();
        var c = client;
        if (c != null) c.Close();
    }

    class Client
    {
        readonly TcpClient tcp;
        readonly NetworkStream s;
        readonly object sendLock = new object();
        public string Peer { get; }

        public Client(TcpClient tcp) { this.tcp = tcp; s = tcp.GetStream(); Peer = tcp.Client.RemoteEndPoint.ToString(); }

        public bool Handshake()
        {
            var sb = new StringBuilder();
            var one = new byte[1];
            while (!sb.ToString().EndsWith("\r\n\r\n"))
            {
                if (s.Read(one, 0, 1) <= 0 || sb.Length > 8192) return false;
                sb.Append((char)one[0]);
            }
            string key = null;
            foreach (var line in sb.ToString().Split(new[] { "\r\n" }, StringSplitOptions.RemoveEmptyEntries))
                if (line.StartsWith("Sec-WebSocket-Key:", StringComparison.OrdinalIgnoreCase)) key = line.Substring(18).Trim();
            if (key == null)
            {
                var no = Encoding.ASCII.GetBytes("HTTP/1.1 400 Bad Request\r\n\r\nSky Glass source: WebSocket only\n");
                s.Write(no, 0, no.Length);
                return false;
            }
            string accept;
            using (var sha = SHA1.Create()) accept = Convert.ToBase64String(sha.ComputeHash(Encoding.ASCII.GetBytes(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
            var ok = Encoding.ASCII.GetBytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n");
            s.Write(ok, 0, ok.Length);
            return true;
        }

        void ReadFully(byte[] b, int n)
        {
            int off = 0;
            while (off < n) { int r = s.Read(b, off, n - off); if (r <= 0) throw new EndOfStreamException("closed"); off += r; }
        }

        /// The next text message, or null when the peer closes.
        public string ReadText()
        {
            var ms = new MemoryStream();
            var h = new byte[8];
            int op0 = 0;
            while (true)
            {
                ReadFully(h, 2);
                int op = h[0] & 0x0f; bool fin = (h[0] & 0x80) != 0, masked = (h[1] & 0x80) != 0;
                long n = h[1] & 0x7f;
                if (n == 126) { ReadFully(h, 2); n = (h[0] << 8) | h[1]; }
                else if (n == 127) { ReadFully(h, 8); n = 0; for (int i = 0; i < 8; i++) n = (n << 8) | h[i]; }
                if (n > (1 << 20)) throw new IOException("message too large");
                var mask = new byte[4];
                if (masked) ReadFully(mask, 4);
                var p = new byte[n];
                ReadFully(p, (int)n);
                if (masked) for (int i = 0; i < p.Length; i++) p[i] ^= mask[i & 3];
                if (op == 8) return null;
                if (op == 9) { Send(10, p, p.Length); continue; }
                if (op == 10) continue;
                if (op != 0) { op0 = op; ms.SetLength(0); }
                ms.Write(p, 0, p.Length);
                if (!fin) continue;
                if (op0 == 1) return Encoding.UTF8.GetString(ms.ToArray());
                ms.SetLength(0);
            }
        }

        void Send(int opcode, byte[] p, int n)
        {
            var head = new byte[10];
            int hl;
            head[0] = (byte)(0x80 | opcode);
            if (n < 126) { head[1] = (byte)n; hl = 2; }
            else if (n < 65536) { head[1] = 126; head[2] = (byte)(n >> 8); head[3] = (byte)n; hl = 4; }
            else { head[1] = 127; for (int i = 0; i < 8; i++) head[2 + i] = (byte)((long)n >> (8 * (7 - i))); hl = 10; }
            lock (sendLock) { s.Write(head, 0, hl); s.Write(p, 0, n); }
        }

        public void SendText(string t) { var b = Encoding.UTF8.GetBytes(t); Send(1, b, b.Length); }

        /// A JSON announcement and the binary message it announces, kept adjacent.
        public void SendPair(string json, byte[] bin)
        {
            var b = Encoding.UTF8.GetBytes(json);
            try { lock (sendLock) { Send(1, b, b.Length); Send(2, bin, bin.Length); } }
            catch (Exception) { Close(); }
        }

        public void Close() { try { tcp.Close(); } catch (Exception) { } }
    }
}

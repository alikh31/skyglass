// Sky Glass SteamVR connector: the core of the driver.
//
// The headset, controller, frame capture and encoder code under third_party/alvr comes from ALVR (MIT). In
// ALVR that C++ is driven by a Rust core through the C functions declared in alvr_server/bindings.h. This
// file implements that boundary instead: configuration, device properties, tracking input and video output,
// with the phone reached through libskysource (the Sky Glass source contract) rather than ALVR's own protocol.

#include "openvr_driver.h"

#include "alvr_server/bindings.h"

extern "C" {
#include "skysource.h"
}

#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <cerrno>
#include <deque>
#include <fstream>
#include <map>
#include <mutex>
#include <string>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include <vector>

namespace {

// ---------- configuration ----------

struct Config {
    int port = 8797;
    std::string name = "SteamVR";
    std::string code;        // pairing code; generated and kept in the state directory when empty
    int eye_width = 1920;    // pixels per eye
    int eye_height = 1088;
    int fps = 60;
    int bitrate_mbps = 50;
    double fov = 88;         // horizontal degrees per eye at start; the phone may ask for another
    double eye_distance = 0.063;
    double head_height = 1.6;
    bool left_hand = false;  // which hand the phone pointer is
    std::string gamepad = "none"; // a joystick device (e.g. /dev/input/js0) to map onto the VR controllers' buttons and sticks
    double tip_deg = 37.4;   // downward tilt of the laser on SteamVR's Touch controller model
    int nvenc_preset = 5;    // 1 fastest .. 7 best
} cfg;

std::string state_dir, runtime_dir;
FILE* log_file = nullptr;
std::mutex log_lock;

std::string env_or(const char* name, const std::string& fallback) {
    const char* v = getenv(name);
    return v && *v ? v : fallback;
}

void make_dirs(const std::string& path) {
    for (size_t i = 1; i <= path.size(); i++)
        if (i == path.size() || path[i] == '/') mkdir(path.substr(0, i).c_str(), 0700);
}

void log_line(const char* level, const char* text) {
    std::lock_guard<std::mutex> g(log_lock);
    if (!log_file) return;
    time_t now = time(nullptr);
    struct tm tm;
    localtime_r(&now, &tm);
    char stamp[32];
    strftime(stamp, sizeof stamp, "%H:%M:%S", &tm);
    size_t n = strlen(text);
    fprintf(log_file, "%s %s %s%s", stamp, level, text, n && text[n - 1] == '\n' ? "" : "\n");
    fflush(log_file);
}

void logf(const char* level, const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    log_line(level, buf);
}

void load_config() {
    std::string home = env_or("HOME", "/tmp");
    std::string conf = env_or("XDG_CONFIG_HOME", home + "/.config") + "/skyglass/bridge.conf";
    state_dir = env_or("XDG_STATE_HOME", home + "/.local/state") + "/skyglass";
    runtime_dir = env_or("XDG_RUNTIME_DIR", "/tmp") + "/skyglass-bridge";
    make_dirs(state_dir);
    make_dirs(runtime_dir);
    log_file = fopen((state_dir + "/bridge.log").c_str(), "a");

    std::ifstream in(conf);
    std::string line;
    while (std::getline(in, line)) {
        size_t eq = line.find('=');
        if (line.empty() || line[0] == '#' || eq == std::string::npos) continue;
        auto trim = [](std::string s) {
            size_t a = s.find_first_not_of(" \t"), b = s.find_last_not_of(" \t\r");
            return a == std::string::npos ? std::string() : s.substr(a, b - a + 1);
        };
        std::string k = trim(line.substr(0, eq)), v = trim(line.substr(eq + 1));
        if (k == "port") cfg.port = atoi(v.c_str());
        else if (k == "name") cfg.name = v;
        else if (k == "code") cfg.code = v;
        else if (k == "eye_width") cfg.eye_width = atoi(v.c_str());
        else if (k == "eye_height") cfg.eye_height = atoi(v.c_str());
        else if (k == "fps") cfg.fps = atoi(v.c_str());
        else if (k == "bitrate_mbps") cfg.bitrate_mbps = atoi(v.c_str());
        else if (k == "fov") cfg.fov = atof(v.c_str());
        else if (k == "eye_distance") cfg.eye_distance = atof(v.c_str());
        else if (k == "head_height") cfg.head_height = atof(v.c_str());
        else if (k == "hand") cfg.left_hand = v == "left";
        else if (k == "gamepad") cfg.gamepad = v;
        else if (k == "tip_deg") cfg.tip_deg = atof(v.c_str());
        else if (k == "nvenc_preset") cfg.nvenc_preset = atoi(v.c_str());
        else if (k == "gpu" || k == "steam_dir") {} // read by the scripts
        else logf("WARN", "bridge.conf: unknown key %s", k.c_str());
    }
    if (cfg.code.empty()) {
        std::string path = state_dir + "/pairing-code";
        std::ifstream have(path);
        if (!(have >> cfg.code)) {
            srand((unsigned)time(nullptr) ^ (unsigned)getpid());
            cfg.code = std::to_string(1000 + rand() % 9000);
            mode_t old = umask(077);
            std::ofstream(path) << cfg.code << "\n";
            umask(old);
        }
    }
}

// The capture layer runs inside SteamVR's compositor and learns the display size from this file.
std::string session_path() { return runtime_dir + "/session.json"; }

void write_session_file() {
    std::ofstream(session_path()) << "{\"steamvr_hmd_init_config\":{\"eye_resolution_width\":" << cfg.eye_width
                                  << ",\"eye_resolution_height\":" << cfg.eye_height << ",\"refresh_rate\":" << cfg.fps
                                  << "}}\n";
}

Settings make_settings() {
    Settings s;
    memset((void*)&s, 0, sizeof s);
    s.m_refreshRate = cfg.fps;
    s.m_renderWidth = (unsigned)cfg.eye_width * 2;
    s.m_renderHeight = (unsigned)cfg.eye_height;
    s.m_recommendedTargetWidth = cfg.eye_width * 2;
    s.m_recommendedTargetHeight = cfg.eye_height;
    s.m_codec = 0;             // H.264
    s.m_h264Profile = 0;       // High
    s.m_encodingGamma = 1.0;
    s.m_enableVbaq = true;
    s.m_encoderQualityPreset = 0; // quality
    s.m_nvencQualityPreset = (unsigned)cfg.nvenc_preset;
    s.m_rateControlMode = 0;   // constant bitrate
    s.m_entropyCoding = 0;     // CABAC
    s.m_nvencTuningPreset = 2; // low latency
    s.m_nvencMultiPass = 2;    // full resolution
    s.m_nvencAdaptiveQuantizationMode = 1; // spatial
    s.m_nvencLowDelayKeyFrameScale = -1;
    s.m_nvencRefreshRate = -1;
    s.m_nvencIntraRefreshPeriod = -1;
    s.m_nvencIntraRefreshCount = -1;
    s.m_nvencMaxNumRefFrames = -1;
    s.m_nvencGopLength = -1;
    s.m_nvencPFrameStrategy = -1;
    s.m_nvencRateControlMode = -1;
    s.m_nvencRcBufferSize = -1;
    s.m_nvencRcInitialDelay = -1;
    s.m_nvencRcMaxBitrate = -1;
    s.m_nvencRcAverageBitrate = -1;
    s.m_minimumIdrIntervalMs = 100;
    s.m_enableControllers = true;
    return s;
}

// ---------- state shared between the phone, the tracking thread and the encoder ----------

uint64_t now_ns() {
    return (uint64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

double rad(double d) { return d * M_PI / 180.0; }
double deg(double r) { return r * 180.0 / M_PI; }

struct SentPose {
    uint64_t ts;
    double q[4];
    int64_t t_ms;
    double fov_h, fov_v;
};

std::mutex state_lock;
sky_source* source = nullptr;
sky_pose phone_pose;
sky_input phone_input = {};
bool have_pose = false, have_pointer = false, pointer_down = false;
double pointer_yaw = 0, pointer_pitch = 0;
uint64_t pointer_pulse_until = 0, pointer_last_up = 0;
double fov_h = 88, want_fov_h = 0;
std::deque<SentPose> sent;
std::vector<uint8_t> config_nals, out_buf;
std::atomic<bool> phone_here{false}, running{false}, streaming{false};
std::atomic<uint64_t> phone_since{0}, last_key{0};
std::atomic<long> frames_in{0}, frames_sent{0}, frames_dropped{0}, frames_unlabelled{0};
std::thread worker, idle_thread;

void on_client(void*, const sky_display* d) {
    phone_here = d != nullptr;
    if (d) {
        phone_since = now_ns();
        logf("INFO", "phone connected (%dx%d, fov %.1f x %.1f, %s)", d->width, d->height, d->fov_h, d->fov_v,
             d->video_h264 ? "h264" : "NO h264");
        RequestIDR();
    } else {
        logf("INFO", "phone left");
        std::lock_guard<std::mutex> g(state_lock);
        have_pose = have_pointer = pointer_down = false;
        phone_input = sky_input{};
    }
}

void on_pose(void*, const sky_pose* p) {
    std::lock_guard<std::mutex> g(state_lock);
    phone_pose = *p;
    have_pose = true;
}

void on_pointer(void*, const sky_pointer* p) {
    uint64_t now = now_ns();
    std::lock_guard<std::mutex> g(state_lock);
    have_pointer = true;
    pointer_yaw = p->yaw;
    pointer_pitch = p->pitch;
    if (p->event == SKY_POINTER_DOWN) pointer_down = true;
    else if (p->event == SKY_POINTER_UP) {
        pointer_down = false;
        pointer_last_up = now;
    } else if (p->event == SKY_POINTER_CLICK) {
        // a tap may arrive as down+up+click or as click alone: only pulse when no press was just seen
        if (!pointer_down && now - pointer_last_up > 400000000ull) pointer_pulse_until = now + 120000000ull;
    } else pointer_down = p->down;
}

void on_input(void*, const sky_input* in) {
    std::lock_guard<std::mutex> g(state_lock);
    phone_input = *in;
}

void on_prefer(void*, double f) {
    std::lock_guard<std::mutex> g(state_lock);
    want_fov_h = std::min(120.0, std::max(30.0, f));
}

void on_source_log(void*, const char* message) { log_line("INFO", message); }

double fov_v_for(double h) { return deg(2 * atan(tan(rad(h) / 2) * cfg.eye_height / cfg.eye_width)); }

void send_views(double h_deg) {
    double th = tan(rad(h_deg) / 2), tv = th * cfg.eye_height / cfg.eye_width;
    FfiViewParams v[2];
    memset(v, 0, sizeof v);
    for (int i = 0; i < 2; i++) {
        v[i].pose.orientation.w = 1;
        v[i].pose.position[0] = (float)((i ? 0.5 : -0.5) * cfg.eye_distance);
        v[i].fov.left = (float)-atan(th);
        v[i].fov.right = (float)atan(th);
        v[i].fov.up = (float)atan(tv);
        v[i].fov.down = (float)-atan(tv);
    }
    SetLocalViewParams(v);
}

uint64_t fnv1a(const char* s);

// ---------- gamepad: the buttons and sticks a phone cannot provide ----------

// A gamepad on the host (Linux joystick interface, Xbox layout) is presented as the buttons and sticks of the
// two virtual Touch controllers, so VR titles that expect motion controllers get a full set of inputs.
std::atomic<int> pad_axis[8], pad_button[16];
std::atomic<bool> pad_present{false};
std::thread pad_thread;

void gamepad_loop() {
    struct js_event { uint32_t time; int16_t value; uint8_t type, number; } e;
    int fd = -1;
    while (running) {
        if (fd < 0) {
            fd = open(cfg.gamepad.c_str(), O_RDONLY | O_NONBLOCK);
            if (fd < 0) {
                pad_present = false;
                for (int i = 0; i < 20 && running; i++) std::this_thread::sleep_for(std::chrono::milliseconds(100));
                continue;
            }
            pad_present = true;
            logf("INFO", "gamepad connected (%s)", cfg.gamepad.c_str());
        }
        ssize_t n = read(fd, &e, sizeof e);
        if (n == (ssize_t)sizeof e) {
            int t = e.type & 0x7f;
            if (t == 2 && e.number < 8) pad_axis[e.number] = e.value;
            else if (t == 1 && e.number < 16) pad_button[e.number] = e.value;
        } else if (n < 0 && errno == EAGAIN) {
            std::this_thread::sleep_for(std::chrono::milliseconds(4));
        } else {
            close(fd);
            fd = -1;
            pad_present = false;
            for (auto& a : pad_axis) a = 0;
            for (auto& b : pad_button) b = 0;
            logf("INFO", "gamepad disconnected");
        }
    }
    if (fd >= 0) close(fd);
}

// Sends a value only when it changed.
std::map<uint64_t, float> input_sent;
void put(const char* hand, const char* input, float v, bool scalar) {
    uint64_t id = fnv1a((std::string("/user/hand/") + hand + "/input/" + input).c_str());
    auto it = input_sent.find(id);
    if (it != input_sent.end() && it->second == v) return;
    input_sent[id] = v;
    FfiButtonValue b;
    if (scalar) {
        b.type = BUTTON_TYPE_SCALAR;
        b.scalar = v;
    } else {
        b.type = BUTTON_TYPE_BINARY;
        b.binary = v != 0;
    }
    SetButton(id, b);
}

float stick(int axis) {
    float v = pad_axis[axis] / 32767.0f;
    return fabsf(v) < 0.12f ? 0 : v;
}

// What each hand's controller should report: gamepad (if mapped) plus the phone's on-screen controller on the
// phone's hand. Touch layout: the right controller has A, B and system; the left has X, Y and menu.
void send_inputs(bool phone_trigger) {
    struct Hand { float x = 0, y = 0, trigger = 0, grip = 0; bool click = false, one = false, two = false, menu = false; } h[2]; // 0 left, 1 right
    if (pad_present) {
        // Xbox layout on the Linux joystick interface: axes LX LY LT RX RY RT, buttons A B X Y LB RB Back Start Guide L3 R3
        h[0].x = stick(0); h[0].y = -stick(1); h[1].x = stick(3); h[1].y = -stick(4);
        h[0].trigger = (pad_axis[2] + 32767) / 65534.0f; h[1].trigger = (pad_axis[5] + 32767) / 65534.0f;
        h[0].click = pad_button[9]; h[1].click = pad_button[10];
        h[1].one = pad_button[0]; h[1].two = pad_button[1]; h[0].one = pad_button[2]; h[0].two = pad_button[3];
        h[0].grip = pad_button[4] ? 1.0f : 0.0f; h[1].grip = pad_button[5] ? 1.0f : 0.0f;
        h[0].menu = pad_button[7]; h[1].menu = pad_button[6] || pad_button[8];
    }
    sky_input in;
    {
        std::lock_guard<std::mutex> g(state_lock);
        in = phone_input;
    }
    Hand& mine = h[cfg.left_hand ? 0 : 1];
    if (in.stick_x != 0 || in.stick_y != 0) { mine.x = (float)in.stick_x; mine.y = (float)in.stick_y; }
    mine.click |= in.stick_click != 0; mine.one |= in.a != 0; mine.two |= in.b != 0; mine.menu |= in.menu != 0;
    if (in.grip) mine.grip = 1.0f;
    if (phone_trigger) mine.trigger = 1.0f;
    for (int k = 0; k < 2; k++) {
        const char* hand = k ? "right" : "left";
        float t = h[k].trigger < 0.03f ? 0 : h[k].trigger;
        put(hand, "thumbstick/x", h[k].x, true);
        put(hand, "thumbstick/y", h[k].y, true);
        put(hand, "thumbstick/touch", h[k].x != 0 || h[k].y != 0 || h[k].click, false);
        put(hand, "thumbstick/click", h[k].click, false);
        put(hand, k ? "a/click" : "x/click", h[k].one, false);
        put(hand, k ? "a/touch" : "x/touch", h[k].one, false);
        put(hand, k ? "b/click" : "y/click", h[k].two, false);
        put(hand, k ? "b/touch" : "y/touch", h[k].two, false);
        put(hand, "squeeze/value", h[k].grip, true);
        put(hand, k ? "system/click" : "menu/click", h[k].menu, false);
        put(hand, "trigger/touch", t > 0, false);
        put(hand, "trigger/value", t, true);
    }
}

// A hand pose whose laser (the controller model's "tip", tilted tip_deg down from the pose a driver sends)
// starts at the hand of the app's arm model and points along (yaw, pitch). World: x east, y up, z south.
FfiDeviceMotion hand_motion(bool left, double yaw, double pitch, double head_yaw) {
    FfiDeviceMotion m;
    memset(&m, 0, sizeof m);
    m.deviceID = fnv1a(left ? "/user/hand/left" : "/user/hand/right");
    double side = left ? -0.20 : 0.20;
    double dx = sin(yaw) * cos(pitch), dy = sin(pitch), dz = -cos(yaw) * cos(pitch);
    double tx = cos(head_yaw) * side + sin(head_yaw) * 0.08 + dx * 0.28;
    double ty = cfg.head_height - 0.42 + dy * 0.28;
    double tz = sin(head_yaw) * side - cos(head_yaw) * 0.08 + dz * 0.28;
    double a = pitch + rad(cfg.tip_deg);
    double cy = cos(-yaw / 2), sy = sin(-yaw / 2), cx = cos(a / 2), sx = sin(a / 2);
    double qw = cy * cx, qx = cy * sx, qy = sy * cx, qz = -sy * sx;
    double vx = left ? 0.016694 : -0.016694, vy = -0.02522, vz = 0.024687;
    double c1x = qy * vz - qz * vy, c1y = qz * vx - qx * vz, c1z = qx * vy - qy * vx;
    double c2x = qy * c1z - qz * c1y, c2y = qz * c1x - qx * c1z, c2z = qx * c1y - qy * c1x;
    m.pose.position[0] = (float)(tx - (vx + 2 * (qw * c1x + c2x)));
    m.pose.position[1] = (float)(ty - (vy + 2 * (qw * c1y + c2y)));
    m.pose.position[2] = (float)(tz - (vz + 2 * (qw * c1z + c2z)));
    m.pose.orientation.w = (float)qw;
    m.pose.orientation.x = (float)qx;
    m.pose.orientation.y = (float)qy;
    m.pose.orientation.z = (float)qz;
    return m;
}


// Head pose in, once per frame. SteamVR's compositor draws each frame with one of these poses, the capture
// layer reads that pose back, and the driver hands us the frame labelled with the timestamp given here.
void tracking_loop() {
    // Let SteamVR finish activating the headset before the encoder and controllers come up.
    for (int i = 0; i < 20 && running; i++) std::this_thread::sleep_for(std::chrono::milliseconds(100));
    if (!running) return;
    if (!InitializeStreaming(make_settings())) {
        logf("ERROR", "could not start streaming");
        return;
    }
    send_views(fov_h);
    RequestDriverResync();
    streaming = true;
    logf("INFO", "streaming %dx%d per eye at %d Hz, %d Mbit/s; phone port %d", cfg.eye_width, cfg.eye_height, cfg.fps,
         cfg.bitrate_mbps, cfg.port);

    const uint64_t step = 1000000000ull / (uint64_t)cfg.fps;
    uint64_t next = now_ns(), next_report = next + 10000000000ull, fov_changed = 0;
    uint32_t seed = 2463534242u;
    long last_in = 0;

    while (running) {
        uint64_t now = now_ns();
        if (now < next) {
            std::this_thread::sleep_for(std::chrono::nanoseconds(std::min<uint64_t>(next - now, 2000000)));
            continue;
        }
        next += step;
        if (next < now) next = now + step;

        sky_pose p;
        bool ok, pointing, pressed;
        double py, pp, change;
        {
            std::lock_guard<std::mutex> g(state_lock);
            ok = have_pose;
            p = phone_pose;
            pointing = have_pointer;
            py = rad(pointer_yaw);
            pp = rad(pointer_pitch);
            pressed = pointer_down || now < pointer_pulse_until;
            change = want_fov_h;
            want_fov_h = 0;
        }
        // Changing the angle re-projects the whole picture: follow the phone's wish only when it differs
        // by 3 degrees or more, and not more often than every 10 s.
        if (change > 0 && fabs(change - fov_h) >= 3 && (!fov_changed || now - fov_changed > 10000000000ull)) {
            fov_changed = now;
            fov_h = change;
            send_views(fov_h);
            logf("INFO", "picture angle now %.0f degrees", fov_h);
        }

        // Always report a pose: SteamVR treats a headset without tracking as idle and stops drawing.
        static const double level_north[4] = {0.70710678118654752, 0.70710678118654752, 0, 0};
        const double* q = ok ? p.q : level_north;
        float o[4];
        sky_quat_to_yup(q, o);
        // The frame's pose is found again by comparing pose values, so every pose must differ from its
        // neighbours: add an invisible roll of at most 0.01 degrees.
        seed ^= seed << 13, seed ^= seed >> 17, seed ^= seed << 5;
        double e = ((seed >> 8) / 16777216.0 - 0.5) * 3.5e-4;
        float sz = (float)sin(e / 2), cz = (float)cos(e / 2);
        FfiDeviceMotion head;
        memset(&head, 0, sizeof head);
        head.deviceID = PathStringToHash("/user/head");
        head.pose.orientation.x = o[0] * cz + o[1] * sz;
        head.pose.orientation.y = o[1] * cz - o[0] * sz;
        head.pose.orientation.z = o[2] * cz + o[3] * sz;
        head.pose.orientation.w = o[3] * cz - o[2] * sz;
        head.pose.position[1] = (float)cfg.head_height;

        // Both hands always exist for SteamVR (a controller without a pose is ignored, buttons included).
        // The phone's hand follows the phone pointer; the other hand, and both when the phone does not point,
        // rest beside the body and aim where the head looks.
        double head_yaw = rad(ok ? p.yaw : 0);
        FfiDeviceMotion hands[2];
        for (int h = 0; h < 2; h++) {
            bool is_left = h == 0, mine = pointing && is_left == cfg.left_hand;
            hands[h] = hand_motion(is_left, mine ? py : head_yaw, mine ? pp : 0, head_yaw);
        }
        // Without a mapped gamepad only the phone's hand exists, and only while the phone points.
        bool both = cfg.gamepad != "none";
        FfiHandData left_data = {both || (pointing && cfg.left_hand) ? &hands[0] : nullptr, nullptr, false, false};
        FfiHandData right_data = {both || (pointing && !cfg.left_hand) ? &hands[1] : nullptr, nullptr, false, false};
        {
            std::lock_guard<std::mutex> g(state_lock);
            SentPose s;
            s.ts = now;
            memcpy(s.q, q, sizeof s.q);
            s.t_ms = ok ? p.t_ms : 0;
            s.fov_h = fov_h;
            s.fov_v = fov_v_for(fov_h);
            sent.push_back(s);
            while (sent.size() > 720) sent.pop_front();
        }
        SetTracking(now, 0, head, left_data, right_data, nullptr, 0);
        send_inputs(pointing && pressed);

        // The contract promises a key frame at least every few seconds; more often right after a connect.
        if (phone_here) {
            uint64_t every = now - phone_since < 4000000000ull ? 500000000ull : 5000000000ull;
            if (now - last_key > every) {
                last_key = now;
                RequestIDR();
            }
        }
        if (now >= next_report) {
            next_report = now + 10000000000ull;
            long in = frames_in;
            logf("INFO", "%.0f frames/s from SteamVR; %ld sent to the phone, %ld dropped, %ld without a pose", (in - last_in) / 10.0,
                 frames_sent.load(), frames_dropped.load(), frames_unlabelled.load());
            last_in = in;
        }
    }
    DeinitializeStreaming();
}

uint64_t fnv1a(const char* s) {
    uint64_t h = 1469598103934665603ull;
    for (; *s; s++) h = (h ^ (unsigned char)*s) * 1099511628211ull;
    return h;
}

void set_string(void* instance, vr::ETrackedDeviceProperty key, const std::string& value) {
    FfiOpenvrProperty p;
    memset(&p, 0, sizeof p);
    p.key = key;
    p.type = FfiOpenvrPropertyType::String;
    snprintf(p.value.string, sizeof p.value.string, "%s", value.c_str());
    SetOpenvrProperty(instance, p);
}
void set_bool(void* instance, vr::ETrackedDeviceProperty key, bool value) {
    FfiOpenvrProperty p;
    memset(&p, 0, sizeof p);
    p.key = key;
    p.type = FfiOpenvrPropertyType::Bool;
    p.value.bool_ = value;
    SetOpenvrProperty(instance, p);
}
void set_float(void* instance, vr::ETrackedDeviceProperty key, float value) {
    FfiOpenvrProperty p;
    memset(&p, 0, sizeof p);
    p.key = key;
    p.type = FfiOpenvrPropertyType::Float;
    p.value.float_ = value;
    SetOpenvrProperty(instance, p);
}
void set_int(void* instance, vr::ETrackedDeviceProperty key, int value) {
    FfiOpenvrProperty p;
    memset(&p, 0, sizeof p);
    p.key = key;
    p.type = FfiOpenvrPropertyType::Int32;
    p.value.int32 = value;
    SetOpenvrProperty(instance, p);
}
void set_u64(void* instance, vr::ETrackedDeviceProperty key, uint64_t value) {
    FfiOpenvrProperty p;
    memset(&p, 0, sizeof p);
    p.key = key;
    p.type = FfiOpenvrPropertyType::Uint64;
    p.value.uint64 = value;
    SetOpenvrProperty(instance, p);
}
void set_icons(void* i, const std::string& base) {
    set_string(i, vr::Prop_NamedIconPathDeviceOff_String, base + "_off.png");
    set_string(i, vr::Prop_NamedIconPathDeviceSearching_String, base + "_searching.gif");
    set_string(i, vr::Prop_NamedIconPathDeviceSearchingAlert_String, base + "_searching_alert.gif");
    set_string(i, vr::Prop_NamedIconPathDeviceReady_String, base + "_ready.png");
    set_string(i, vr::Prop_NamedIconPathDeviceReadyAlert_String, base + "_ready_alert.png");
    set_string(i, vr::Prop_NamedIconPathDeviceAlertLow_String, base + "_ready_low.png");
    set_string(i, vr::Prop_NamedIconPathDeviceStandby_String, base + "_standby.png");
    set_string(i, vr::Prop_NamedIconPathDeviceStandbyAlert_String, base + "_standby_alert.gif");
}

// The virtual devices present themselves as a Quest 2 with Touch controllers, as ALVR's default does: games
// and SteamVR ship bindings and models for those.
const char* HEAD_SERIAL = "SKYGLASS0001";
std::string serial_of(uint64_t id) {
    if (id == fnv1a("/user/head")) return HEAD_SERIAL;
    if (id == fnv1a("/user/hand/left")) return std::string(HEAD_SERIAL) + "_Controller_Left";
    if (id == fnv1a("/user/hand/right")) return std::string(HEAD_SERIAL) + "_Controller_Right";
    return "Unknown";
}

const char* RIGHT_INPUTS[] = {"a/click", "a/touch", "b/click", "b/touch", "system/click", "squeeze/value", "trigger/value",
                              "trigger/touch", "thumbstick/x", "thumbstick/y", "thumbstick/click", "thumbstick/touch",
                              "thumbrest/touch"};
const char* LEFT_INPUTS[] = {"x/click", "x/touch", "y/click", "y/touch", "menu/click", "squeeze/value", "trigger/value",
                             "trigger/touch", "thumbstick/x", "thumbstick/y", "thumbstick/click", "thumbstick/touch",
                             "thumbrest/touch"};

} // namespace

// ---------- the functions the driver code calls ----------

extern "C" {

void LogError(const char* s) { log_line("ERROR", s); }
void LogWarn(const char* s) { log_line("WARN", s); }
void LogInfo(const char* s) { log_line("INFO", s); }
void LogDebug(const char*) {}
void LogEncoder(const char*) {}
void LogPeriodically(const char* tag, const char* s) {
    static std::map<std::string, uint64_t> last;
    static std::mutex m;
    uint64_t now = now_ns();
    {
        std::lock_guard<std::mutex> g(m);
        uint64_t& t = last[tag];
        if (t && now - t < 5000000000ull) return;
        t = now;
    }
    log_line("INFO", s);
}

unsigned long long PathStringToHash(const char* path) { return fnv1a(path); }

void DriverReadyIdle(bool setDefaultChaperone) {
    if (idle_thread.joinable()) return;
    idle_thread = std::thread([setDefaultChaperone] {
        InitOpenvrClient();
        if (setDefaultChaperone) SetChaperoneArea(2.0f, 2.0f); // must not run on SteamVR's own thread
    });
}

void SetVideoConfigNals(const unsigned char* buffer, int len, int codec) {
    if (codec != 0) logf("WARN", "encoder produced codec %d; only H.264 is supported", codec);
    std::lock_guard<std::mutex> g(state_lock);
    config_nals.assign(buffer, buffer + len);
}

void VideoSend(unsigned long long ts, unsigned char* buf, int len, bool isIdr) {
    frames_in++;
    if (!phone_here || !source) return;
    sky_frame f;
    memset(&f, 0, sizeof f);
    f.format = SKY_FORMAT_H264;
    f.stereo = SKY_STEREO_LEFT_RIGHT;
    f.key = isIdr;
    std::unique_lock<std::mutex> g(state_lock);
    const SentPose* hit = nullptr;
    for (auto it = sent.rbegin(); it != sent.rend(); ++it)
        if (it->ts == ts) {
            hit = &*it;
            break;
        }
    if (!hit) { // drawn with a pose we did not send (start-up): nothing correct to show
        frames_unlabelled++;
        return;
    }
    memcpy(f.q, hit->q, sizeof f.q);
    f.t_ms = hit->t_ms;
    f.fov_h = hit->fov_h;
    f.fov_v = hit->fov_v;
    if (isIdr && !config_nals.empty()) { // the phone needs the parameter sets in front of every key frame
        out_buf.assign(config_nals.begin(), config_nals.end());
        out_buf.insert(out_buf.end(), buf, buf + len);
        f.data = out_buf.data();
        f.size = out_buf.size();
    } else {
        f.data = buf;
        f.size = (size_t)len;
    }
    int r = sky_source_send_frame(source, &f);
    g.unlock();
    if (r == SKY_OK) {
        frames_sent++;
        if (isIdr) last_key = now_ns();
    } else if (r == SKY_NEED_KEY) {
        frames_dropped++;
        RequestIDR();
    }
}

void HapticsSend(unsigned long long, float, float, float) {}
void ReportPresent(unsigned long long, unsigned long long) {}
void ReportComposed(unsigned long long, unsigned long long) {}
void ReportEncoderFoveationCenters(unsigned long long, float, float, float, float) {}
FfiFoveationCenters GetEyeTrackedFoveationCenters(unsigned long long) {
    FfiFoveationCenters c;
    memset(&c, 0, sizeof c);
    return c;
}

FfiDynamicEncoderParams GetDynamicEncoderParams() {
    static std::atomic<bool> told{false};
    FfiDynamicEncoderParams p;
    memset(&p, 0, sizeof p);
    if (!told.exchange(true)) {
        p.updated = 1;
        p.bitrate_bps = (unsigned long long)cfg.bitrate_mbps * 1000000ull;
        p.framerate = (float)cfg.fps;
    }
    return p;
}

unsigned long long GetSerialNumber(unsigned long long deviceID, char* out) {
    std::string s = serial_of(deviceID);
    if (out) memcpy(out, s.c_str(), s.size() + 1);
    return s.size() + 1;
}

void SetOpenvrProps(void* i, unsigned long long id) {
    std::string serial = serial_of(id);
    if (id == fnv1a("/user/head")) {
        set_string(i, vr::Prop_TrackingSystemName_String, "oculus");
        set_string(i, vr::Prop_ModelNumber_String, "Miramar");
        set_string(i, vr::Prop_ManufacturerName_String, "Oculus");
        set_string(i, vr::Prop_RenderModelName_String, "generic_hmd");
        set_string(i, vr::Prop_DriverVersion_String, "1.55.0");
        set_string(i, vr::Prop_RegisteredDeviceType_String, std::string("oculus/") + HEAD_SERIAL);
        set_icons(i, "{oculus}/icons/quest_headset");
        set_float(i, vr::Prop_UserIpdMeters_Float, (float)cfg.eye_distance);
        set_float(i, vr::Prop_UserHeadToEyeDepthMeters_Float, 0.0f);
        set_float(i, vr::Prop_SecondsFromVsyncToPhotons_Float, 0.0f);
        set_u64(i, vr::Prop_CurrentUniverseId_Uint64, 2);
        set_bool(i, vr::Prop_DeviceProvidesBatteryStatus_Bool, false);
        set_bool(i, vr::Prop_ContainsProximitySensor_Bool, false);
        return;
    }
    bool left = id == fnv1a("/user/hand/left"), right = id == fnv1a("/user/hand/right");
    if (!left && !right) return;
    set_string(i, vr::Prop_ManufacturerName_String, "Oculus");
    set_string(i, vr::Prop_ModelNumber_String, left ? "Miramar (Left Controller)" : "Miramar (Right Controller)");
    set_string(i, vr::Prop_RenderModelName_String, left ? "oculus_quest2_controller_left" : "oculus_quest2_controller_right");
    set_string(i, vr::Prop_TrackingSystemName_String, "oculus");
    set_string(i, vr::Prop_ControllerType_String, "oculus_touch");
    set_string(i, vr::Prop_InputProfilePath_String, "{oculus}/input/touch_profile.json");
    set_string(i, vr::Prop_RegisteredDeviceType_String,
               std::string("oculus/") + HEAD_SERIAL + (left ? "_Controller_Left" : "_Controller_Right"));
    set_icons(i, left ? "{oculus}/icons/rifts_left_controller" : "{oculus}/icons/rifts_right_controller");
    set_string(i, vr::Prop_SerialNumber_String, serial);
    set_string(i, vr::Prop_AttachedDeviceId_String, serial);
    set_u64(i, vr::Prop_SupportedButtons_Uint64, 0xFFFFFFFFFFFFFFFFull);
    set_bool(i, vr::Prop_DeviceProvidesBatteryStatus_Bool, false);
    set_int(i, vr::Prop_Axis0Type_Int32, 2); // joystick
    set_int(i, vr::Prop_ControllerRoleHint_Int32, left ? 1 : 2);
}

void RegisterButtons(void* instance, unsigned long long id) {
    bool left = id == fnv1a("/user/hand/left");
    if (!left && id != fnv1a("/user/hand/right")) return;
    const char* const* inputs = left ? LEFT_INPUTS : RIGHT_INPUTS;
    for (int k = 0; k < 13; k++) {
        std::string path = std::string(left ? "/user/hand/left/input/" : "/user/hand/right/input/") + inputs[k];
        RegisterButton(instance, fnv1a(path.c_str()));
    }
}

void WaitForVSync() { std::this_thread::sleep_for(std::chrono::milliseconds(8)); }

// Called by the driver from SteamVR's Init(), before any device exists.
void InitializeRuntime() {
    static std::atomic<bool> once{false};
    if (once.exchange(true)) return;
    load_config();
    write_session_file();
    static std::string session = session_path(), root = runtime_dir;
    g_sessionPath = session.c_str();
    g_driverRootDir = root.c_str();
    fov_h = cfg.fov;

    // embedded shaders (see shaders.cpp)
    extern void sky_bridge_set_shaders();
    sky_bridge_set_shaders();

    // true: register the headset now, at SteamVR start (registering it later makes SteamVR restart itself)
    CppInit(true, make_settings());

    sky_config sc;
    memset(&sc, 0, sizeof sc);
    sc.name = cfg.name.c_str();
    sc.code = cfg.code.c_str();
    sc.port = (uint16_t)cfg.port;
    sc.kind = SKY_KIND_VIEWPORT;
    sc.pose_hz = cfg.fps;
    sc.callbacks.on_client = on_client;
    sc.callbacks.on_pose = on_pose;
    sc.callbacks.on_pointer = on_pointer;
    sc.callbacks.on_prefer = on_prefer;
    sc.callbacks.on_log = on_source_log;
    sc.callbacks.on_input = on_input;
    source = sky_source_start(&sc);
    if (!source) logf("ERROR", "cannot listen on port %d; the phone will not be able to connect", cfg.port);

    running = true;
    worker = std::thread(tracking_loop);
    if (cfg.gamepad != "none") pad_thread = std::thread(gamepad_loop);
    logf("INFO", "Sky Glass SteamVR connector started");
}

void ShutdownRuntime() {
    running = false;
    if (worker.joinable()) worker.join();
    if (idle_thread.joinable()) idle_thread.join();
    if (pad_thread.joinable()) pad_thread.join();
    if (source) {
        sky_source_stop(source);
        source = nullptr;
    }
    logf("INFO", "connector stopped");
}

// SteamVR's entry point into a driver.
__attribute__((visibility("default"))) void* HmdDriverFactory(const char* interface_name, int* return_code) {
    return CppOpenvrEntryPoint(interface_name, return_code);
}

} // extern "C"

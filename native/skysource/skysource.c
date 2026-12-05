/* skysource: see skysource.h. WebSocket server (RFC 6455) + the contract's messages. */
#define _GNU_SOURCE
#include "skysource.h"

#include <arpa/inet.h>
#include <errno.h>
#include <linux/sockios.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/uio.h>
#include <unistd.h>

#define MAX_TEXT (64 * 1024)      /* largest message accepted from the phone */
#define BACKLOG_LIMIT (768 * 1024) /* unsent bytes after which video frames are dropped */

struct sky_source {
    char name[128], code[64];
    sky_kind kind;
    int pose_hz;
    uint16_t port;
    sky_callbacks cb;

    int listen_fd;
    pthread_t accept_thread;
    volatile int stop;

    pthread_mutex_t lock; /* fd, generation, need_key, pose, writes */
    int fd;               /* the paired client, or -1 */
    unsigned generation;  /* changes with every paired client */
    int need_key;
    sky_pose pose;
    int has_pose;
};

struct conn {
    sky_source *s;
    int fd;
};

/* ---------- small helpers ---------- */

static void logf_(sky_source *s, const char *fmt, ...) {
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    if (s && s->cb.on_log) s->cb.on_log(s->cb.user, buf);
    else fprintf(stderr, "skysource: %s\n", buf);
}

static int send_all(int fd, const struct iovec *iov_in, int count) {
    struct iovec iov[4];
    if (count > 4) return -1;
    memcpy(iov, iov_in, sizeof(struct iovec) * count);
    int at = 0;
    while (at < count) {
        struct msghdr m = {0};
        m.msg_iov = iov + at;
        m.msg_iovlen = count - at;
        ssize_t n = sendmsg(fd, &m, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        while (n > 0 && at < count) {
            if ((size_t)n >= iov[at].iov_len) {
                n -= iov[at].iov_len;
                at++;
            } else {
                iov[at].iov_base = (char *)iov[at].iov_base + n;
                iov[at].iov_len -= n;
                n = 0;
            }
        }
        while (at < count && iov[at].iov_len == 0) at++;
    }
    return 0;
}

static int recv_all(int fd, void *buf, size_t len) {
    uint8_t *p = buf;
    while (len) {
        ssize_t n = recv(fd, p, len, 0);
        if (n == 0) return -1;
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        p += n;
        len -= n;
    }
    return 0;
}

/* Numbers are written and read by hand so a host program's locale cannot change the decimal point. */
static int put_num(char *out, double v, int decimals) {
    char *p = out;
    if (v != v) v = 0;
    if (v < 0) {
        *p++ = '-';
        v = -v;
    }
    double scale = 1;
    for (int i = 0; i < decimals; i++) scale *= 10;
    if (v > 9e15) v = 9e15;
    double whole_d = (double)(unsigned long long)v;
    unsigned long long whole = (unsigned long long)whole_d;
    unsigned long long frac = (unsigned long long)((v - whole_d) * scale + 0.5);
    if (frac >= (unsigned long long)scale) {
        frac = 0;
        whole++;
    }
    p += sprintf(p, "%llu", whole);
    if (decimals > 0) p += sprintf(p, ".%0*llu", decimals, frac);
    return (int)(p - out);
}

static double get_num(const char *p) {
    double sign = 1, v = 0;
    if (*p == '-') {
        sign = -1;
        p++;
    }
    while (*p >= '0' && *p <= '9') v = v * 10 + (*p++ - '0');
    if (*p == '.') {
        double f = 0.1;
        p++;
        while (*p >= '0' && *p <= '9') {
            v += (*p++ - '0') * f;
            f *= 0.1;
        }
    }
    if (*p == 'e' || *p == 'E') {
        p++;
        int es = 1, e = 0;
        if (*p == '-') {
            es = -1;
            p++;
        } else if (*p == '+') p++;
        while (*p >= '0' && *p <= '9' && e < 400) e = e * 10 + (*p++ - '0');
        double m = 1;
        for (int i = 0; i < e; i++) m *= 10;
        v = es > 0 ? v * m : v / m;
    }
    return sign * v;
}

/* ---------- JSON reading (just enough for the contract's flat messages) ---------- */

static const char *jws(const char *p) {
    while (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r') p++;
    return p;
}

static const char *jskip_string(const char *p) { /* p at the opening quote */
    for (p++; *p; p++) {
        if (*p == '\\' && p[1]) p++;
        else if (*p == '"') return p + 1;
    }
    return p;
}

static const char *jskip(const char *p) { /* skips one value */
    p = jws(p);
    if (*p == '"') return jskip_string(p);
    if (*p == '{' || *p == '[') {
        int depth = 0;
        for (; *p; p++) {
            if (*p == '"') {
                p = jskip_string(p) - 1;
                if (!p[1]) return p + 1;
            } else if (*p == '{' || *p == '[') depth++;
            else if (*p == '}' || *p == ']') {
                if (--depth == 0) return p + 1;
            }
        }
        return p;
    }
    while (*p && *p != ',' && *p != '}' && *p != ']') p++;
    return p;
}

/* obj points at '{'. Returns the value of the member `key` at this level, or NULL. */
static const char *jfind(const char *obj, const char *key) {
    if (!obj) return NULL;
    const char *p = jws(obj);
    if (*p != '{') return NULL;
    p++;
    size_t klen = strlen(key);
    for (;;) {
        p = jws(p);
        if (*p != '"') return NULL;
        const char *k = p + 1;
        const char *after = jskip_string(p);
        size_t len = (size_t)(after - 1 - k);
        p = jws(after);
        if (*p != ':') return NULL;
        p = jws(p + 1);
        if (len == klen && memcmp(k, key, klen) == 0) return p;
        p = jws(jskip(p));
        if (*p != ',') return NULL;
        p++;
    }
}

static double jnum(const char *obj, const char *key, double fallback) {
    const char *v = jfind(obj, key);
    if (!v || !(*v == '-' || (*v >= '0' && *v <= '9'))) return fallback;
    return get_num(v);
}

static int jbool(const char *obj, const char *key) {
    const char *v = jfind(obj, key);
    return v && *v == 't';
}

static int jstr(const char *obj, const char *key, char *out, size_t size) {
    const char *v = jfind(obj, key);
    out[0] = 0;
    if (!v || *v != '"') return 0;
    size_t n = 0;
    for (v++; *v && *v != '"' && n + 1 < size; v++) {
        if (*v == '\\' && v[1]) v++;
        out[n++] = *v;
    }
    out[n] = 0;
    return 1;
}

static int jarray_has(const char *obj, const char *key, const char *item) {
    const char *v = jfind(obj, key);
    if (!v || *v != '[') return 0;
    const char *end = jskip(v);
    char quoted[64];
    snprintf(quoted, sizeof quoted, "\"%s\"", item);
    const char *hit = strstr(v, quoted);
    return hit && hit < end;
}

static int put_escaped(char *out, size_t size, const char *in) {
    size_t n = 0;
    for (; *in && n + 3 < size; in++) {
        unsigned char c = (unsigned char)*in;
        if (c < 0x20) continue;
        if (c == '"' || c == '\\') out[n++] = '\\';
        out[n++] = (char)c;
    }
    out[n] = 0;
    return (int)n;
}

/* ---------- SHA-1 and base64 for the WebSocket handshake ---------- */

static uint32_t rol(uint32_t v, int n) { return (v << n) | (v >> (32 - n)); }

static void sha1(const uint8_t *data, size_t len, uint8_t out[20]) {
    uint32_t h[5] = {0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0};
    size_t total = ((len + 8) / 64 + 1) * 64;
    uint8_t *msg = calloc(1, total);
    memcpy(msg, data, len);
    msg[len] = 0x80;
    uint64_t bits = (uint64_t)len * 8;
    for (int i = 0; i < 8; i++) msg[total - 1 - i] = (uint8_t)(bits >> (8 * i));
    for (size_t off = 0; off < total; off += 64) {
        uint32_t w[80];
        for (int i = 0; i < 16; i++)
            w[i] = (uint32_t)msg[off + 4 * i] << 24 | (uint32_t)msg[off + 4 * i + 1] << 16 |
                   (uint32_t)msg[off + 4 * i + 2] << 8 | msg[off + 4 * i + 3];
        for (int i = 16; i < 80; i++) w[i] = rol(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
        uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4];
        for (int i = 0; i < 80; i++) {
            uint32_t f, k;
            if (i < 20) f = (b & c) | (~b & d), k = 0x5A827999;
            else if (i < 40) f = b ^ c ^ d, k = 0x6ED9EBA1;
            else if (i < 60) f = (b & c) | (b & d) | (c & d), k = 0x8F1BBCDC;
            else f = b ^ c ^ d, k = 0xCA62C1D6;
            uint32_t t = rol(a, 5) + f + e + k + w[i];
            e = d, d = c, c = rol(b, 30), b = a, a = t;
        }
        h[0] += a, h[1] += b, h[2] += c, h[3] += d, h[4] += e;
    }
    free(msg);
    for (int i = 0; i < 5; i++)
        for (int j = 0; j < 4; j++) out[4 * i + j] = (uint8_t)(h[i] >> (24 - 8 * j));
}

static void base64(const uint8_t *in, size_t len, char *out) {
    static const char T[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    size_t o = 0;
    for (size_t i = 0; i < len; i += 3) {
        uint32_t v = (uint32_t)in[i] << 16;
        if (i + 1 < len) v |= (uint32_t)in[i + 1] << 8;
        if (i + 2 < len) v |= in[i + 2];
        out[o++] = T[v >> 18 & 63];
        out[o++] = T[v >> 12 & 63];
        out[o++] = i + 1 < len ? T[v >> 6 & 63] : '=';
        out[o++] = i + 2 < len ? T[v & 63] : '=';
    }
    out[o] = 0;
}

/* ---------- WebSocket ---------- */

static int ws_handshake(int fd) {
    char req[4096];
    size_t n = 0;
    while (n + 1 < sizeof req) {
        ssize_t r = recv(fd, req + n, sizeof req - 1 - n, 0);
        if (r <= 0) return -1;
        n += r;
        req[n] = 0;
        if (strstr(req, "\r\n\r\n")) break;
    }
    const char *k = strcasestr(req, "Sec-WebSocket-Key:");
    if (!k) return -1;
    k += 18;
    while (*k == ' ') k++;
    char joined[128];
    size_t kl = strcspn(k, "\r\n ");
    if (kl > 64) return -1;
    memcpy(joined, k, kl);
    strcpy(joined + kl, "258EAFA5-E914-47DA-95CA-C5AB0DC85B11");
    uint8_t digest[20];
    sha1((const uint8_t *)joined, strlen(joined), digest);
    char accept[32];
    base64(digest, 20, accept);
    char resp[256];
    int len = snprintf(resp, sizeof resp,
                       "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                       "Sec-WebSocket-Accept: %s\r\n\r\n",
                       accept);
    struct iovec iov = {resp, (size_t)len};
    return send_all(fd, &iov, 1);
}

static int ws_header(uint8_t *h, int opcode, size_t len) {
    h[0] = (uint8_t)(0x80 | opcode);
    if (len < 126) {
        h[1] = (uint8_t)len;
        return 2;
    }
    if (len < 65536) {
        h[1] = 126;
        h[2] = (uint8_t)(len >> 8);
        h[3] = (uint8_t)len;
        return 4;
    }
    h[1] = 127;
    for (int i = 0; i < 8; i++) h[2 + i] = (uint8_t)((uint64_t)len >> (56 - 8 * i));
    return 10;
}

/* Caller holds the lock (or owns the socket exclusively). */
static int ws_send(int fd, int opcode, const void *data, size_t len) {
    uint8_t h[10];
    struct iovec iov[2] = {{h, (size_t)ws_header(h, opcode, len)}, {(void *)data, len}};
    return send_all(fd, iov, len ? 2 : 1);
}

/* Reads one whole message into buf. Returns the opcode (1 text, 2 binary, 8 close, 9 ping) or -1. */
static int ws_read(int fd, char *buf, size_t size, size_t *out_len) {
    size_t total = 0;
    int first = -1;
    for (;;) {
        uint8_t h[2];
        if (recv_all(fd, h, 2)) return -1;
        int fin = h[0] & 0x80, op = h[0] & 0x0f, masked = h[1] & 0x80;
        uint64_t len = h[1] & 0x7f;
        if (len == 126) {
            uint8_t e[2];
            if (recv_all(fd, e, 2)) return -1;
            len = (uint64_t)e[0] << 8 | e[1];
        } else if (len == 127) {
            uint8_t e[8];
            if (recv_all(fd, e, 8)) return -1;
            len = 0;
            for (int i = 0; i < 8; i++) len = len << 8 | e[i];
        }
        uint8_t mask[4] = {0};
        if (masked && recv_all(fd, mask, 4)) return -1;
        if (len > size - 1 - total) return -1;
        if (recv_all(fd, buf + total, (size_t)len)) return -1;
        if (masked)
            for (uint64_t i = 0; i < len; i++) buf[total + i] ^= mask[i & 3];
        if (op >= 8) { /* control frames may sit between fragments */
            if (first < 0 || op == 8) {
                *out_len = (size_t)len;
                buf[total + len] = 0;
                if (first >= 0) memmove(buf, buf + total, (size_t)len + 1);
                return op;
            }
            continue; /* a ping inside a fragmented message: ignored */
        }
        if (first < 0) first = op;
        total += (size_t)len;
        if (fin) {
            buf[total] = 0;
            *out_len = total;
            return first;
        }
    }
}

/* ---------- the contract ---------- */

static void refuse(sky_source *s, int fd, const char *reason) {
    char msg[200];
    int n = snprintf(msg, sizeof msg, "{\"type\":\"error\",\"reason\":\"%s\"}", reason);
    ws_send(fd, 1, msg, (size_t)n);
    ws_send(fd, 8, NULL, 0);
    logf_(s, "refused a client: %s", reason);
}

static void handle_text(sky_source *s, const char *m) {
    char type[24];
    jstr(m, "type", type, sizeof type);
    if (!strcmp(type, "pose")) {
        const char *q = jfind(m, "q");
        if (!q || *q != '[') return;
        sky_pose p;
        memset(&p, 0, sizeof p);
        const char *c = q + 1;
        for (int i = 0; i < 4; i++) {
            c = jws(c);
            p.q[i] = get_num(c);
            c = jws(jskip(c));
            if (*c == ',') c++;
            else if (i < 3) return;
        }
        p.t_ms = (int64_t)jnum(m, "t", 0);
        p.yaw = jnum(m, "yaw", 0);
        p.pitch = jnum(m, "pitch", 0);
        p.roll = jnum(m, "roll", 0);
        pthread_mutex_lock(&s->lock);
        s->pose = p;
        s->has_pose = 1;
        pthread_mutex_unlock(&s->lock);
        if (s->cb.on_pose) s->cb.on_pose(s->cb.user, &p);
    } else if (!strcmp(type, "pointer")) {
        if (!s->cb.on_pointer) return;
        sky_pointer p;
        memset(&p, 0, sizeof p);
        char ev[12];
        jstr(m, "event", ev, sizeof ev);
        p.event = !strcmp(ev, "down") ? SKY_POINTER_DOWN
                  : !strcmp(ev, "up") ? SKY_POINTER_UP
                  : !strcmp(ev, "click") ? SKY_POINTER_CLICK
                  : SKY_POINTER_MOVE;
        p.yaw = jnum(m, "yaw", 0);
        p.pitch = jnum(m, "pitch", 0);
        p.down = jbool(m, "down");
        p.has_uv = jfind(m, "u") && jfind(m, "v");
        p.u = jnum(m, "u", 0);
        p.v = jnum(m, "v", 0);
        s->cb.on_pointer(s->cb.user, &p);
    } else if (!strcmp(type, "input")) {
        if (!s->cb.on_input) return;
        sky_input in;
        memset(&in, 0, sizeof in);
        const char *st = jfind(m, "stick");
        if (st && *st == '[') {
            const char *c = jws(st + 1);
            in.stick_x = get_num(c);
            c = jws(jskip(c));
            if (*c == ',') in.stick_y = get_num(jws(c + 1));
        }
        in.a = jarray_has(m, "buttons", "a");
        in.b = jarray_has(m, "buttons", "b");
        in.grip = jarray_has(m, "buttons", "grip");
        in.menu = jarray_has(m, "buttons", "menu");
        in.stick_click = jarray_has(m, "buttons", "stick");
        s->cb.on_input(s->cb.user, &in);
    } else if (!strcmp(type, "prefer")) {
        double f = jnum(m, "fovH", 0);
        if (f > 0 && s->cb.on_prefer) s->cb.on_prefer(s->cb.user, f);
    }
}

static void *client_thread(void *arg) {
    struct conn *c = arg;
    sky_source *s = c->s;
    int fd = c->fd;
    free(c);

    int one = 1, idle = 5, interval = 2, count = 3, user_timeout = 8000, sndbuf = 4 << 20;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    setsockopt(fd, SOL_SOCKET, SO_KEEPALIVE, &one, sizeof one);
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPIDLE, &idle, sizeof idle);
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPINTVL, &interval, sizeof interval);
    setsockopt(fd, IPPROTO_TCP, TCP_KEEPCNT, &count, sizeof count);
    setsockopt(fd, IPPROTO_TCP, TCP_USER_TIMEOUT, &user_timeout, sizeof user_timeout);
    setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sndbuf, sizeof sndbuf);
    struct timeval hello_wait = {10, 0}, none = {0, 0}, send_wait = {3, 0};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &hello_wait, sizeof hello_wait);
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &send_wait, sizeof send_wait);

    char *buf = malloc(MAX_TEXT);
    size_t len = 0;
    unsigned mine = 0;
    int paired = 0;

    if (!buf || ws_handshake(fd)) goto out;
    int op = ws_read(fd, buf, MAX_TEXT, &len);
    char type[24], code[64];
    if (op != 1) goto out;
    jstr(buf, "type", type, sizeof type);
    jstr(buf, "code", code, sizeof code);
    if (strcmp(type, "hello")) {
        refuse(s, fd, "expected hello");
        goto out;
    }
    if ((int)jnum(buf, "protocol", 0) != SKY_PROTOCOL) {
        refuse(s, fd, "unsupported protocol");
        goto out;
    }
    if (strcmp(code, s->code)) {
        refuse(s, fd, "wrong pairing code");
        goto out;
    }
    sky_display d;
    memset(&d, 0, sizeof d);
    const char *disp = jfind(buf, "display");
    d.width = (int)jnum(disp, "width", 0);
    d.height = (int)jnum(disp, "height", 0);
    d.fov_h = jnum(disp, "fovH", 0);
    d.fov_v = jnum(disp, "fovV", 0);
    d.refresh_hz = jnum(disp, "refreshHz", 0);
    d.stereo = jbool(disp, "stereo");
    d.video_h264 = jarray_has(buf, "video", "h264");

    char name[300], welcome[420];
    put_escaped(name, sizeof name, s->name);
    int wl = snprintf(welcome, sizeof welcome,
                      "{\"type\":\"welcome\",\"protocol\":1,\"name\":\"%s\",\"kind\":\"%s\",\"poseHz\":%d}", name,
                      s->kind == SKY_KIND_PANO ? "pano" : "viewport", s->pose_hz);
    if (ws_send(fd, 1, welcome, (size_t)wl)) goto out;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &none, sizeof none);

    /* The newest paired client wins: a phone that lost Wi-Fi must not wait for its old connection to die. */
    pthread_mutex_lock(&s->lock);
    if (s->fd >= 0) shutdown(s->fd, SHUT_RDWR);
    s->fd = fd;
    mine = ++s->generation;
    s->need_key = 1;
    s->has_pose = 0;
    pthread_mutex_unlock(&s->lock);
    paired = 1;
    logf_(s, "client connected (%dx%d, %s)", d.width, d.height, d.video_h264 ? "h264" : "stills only");
    if (s->cb.on_client) s->cb.on_client(s->cb.user, &d);

    for (;;) {
        op = ws_read(fd, buf, MAX_TEXT, &len);
        if (op < 0 || op == 8) break;
        if (op == 9) {
            pthread_mutex_lock(&s->lock);
            int bad = ws_send(fd, 10, buf, len);
            pthread_mutex_unlock(&s->lock);
            if (bad) break;
        } else if (op == 1) {
            handle_text(s, buf);
        }
    }

out:
    if (paired) {
        int was_current;
        pthread_mutex_lock(&s->lock);
        was_current = s->generation == mine && s->fd == fd;
        if (was_current) s->fd = -1;
        pthread_mutex_unlock(&s->lock);
        if (was_current) {
            logf_(s, "client left");
            if (s->cb.on_client) s->cb.on_client(s->cb.user, NULL);
        }
    }
    /* Close under the lock so a sender never writes to a recycled descriptor. */
    pthread_mutex_lock(&s->lock);
    close(fd);
    pthread_mutex_unlock(&s->lock);
    free(buf);
    return NULL;
}

static void *accept_thread(void *arg) {
    sky_source *s = arg;
    while (!s->stop) {
        int fd = accept(s->listen_fd, NULL, NULL);
        if (fd < 0) {
            if (s->stop) break;
            if (errno == EINTR) continue;
            usleep(100000);
            continue;
        }
        struct conn *c = malloc(sizeof *c);
        pthread_t t;
        if (!c) {
            close(fd);
            continue;
        }
        c->s = s;
        c->fd = fd;
        if (pthread_create(&t, NULL, client_thread, c)) {
            close(fd);
            free(c);
        } else pthread_detach(t);
    }
    return NULL;
}

sky_source *sky_source_start(const sky_config *config) {
    sky_source *s = calloc(1, sizeof *s);
    if (!s) return NULL;
    snprintf(s->name, sizeof s->name, "%s", config->name ? config->name : "Source");
    snprintf(s->code, sizeof s->code, "%s", config->code ? config->code : "");
    s->kind = config->kind;
    s->pose_hz = config->pose_hz;
    s->port = config->port;
    s->cb = config->callbacks;
    s->fd = -1;
    pthread_mutex_init(&s->lock, NULL);

    s->listen_fd = socket(AF_INET, SOCK_STREAM, 0);
    int one = 1;
    setsockopt(s->listen_fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_port = htons(config->port);
    a.sin_addr.s_addr = htonl(INADDR_ANY);
    if (config->bind && inet_pton(AF_INET, config->bind, &a.sin_addr) != 1) {
        logf_(s, "bad bind address %s", config->bind);
        goto fail;
    }
    if (s->listen_fd < 0 || bind(s->listen_fd, (struct sockaddr *)&a, sizeof a) || listen(s->listen_fd, 8)) {
        logf_(s, "cannot listen on port %d: %s", config->port, strerror(errno));
        goto fail;
    }
    if (pthread_create(&s->accept_thread, NULL, accept_thread, s)) goto fail;
    logf_(s, "listening on port %d", config->port);
    return s;
fail:
    if (s->listen_fd >= 0) close(s->listen_fd);
    free(s);
    return NULL;
}

void sky_source_stop(sky_source *s) {
    if (!s) return;
    s->stop = 1;
    shutdown(s->listen_fd, SHUT_RDWR);
    close(s->listen_fd);
    pthread_join(s->accept_thread, NULL);
    pthread_mutex_lock(&s->lock);
    if (s->fd >= 0) shutdown(s->fd, SHUT_RDWR);
    pthread_mutex_unlock(&s->lock);
    /* Client threads are detached and still hold s for a moment; give them time to leave. */
    for (int i = 0; i < 50; i++) {
        pthread_mutex_lock(&s->lock);
        int gone = s->fd < 0;
        pthread_mutex_unlock(&s->lock);
        if (gone) break;
        usleep(20000);
    }
    usleep(50000);
    free(s);
}

int sky_source_connected(sky_source *s) {
    pthread_mutex_lock(&s->lock);
    int c = s->fd >= 0;
    pthread_mutex_unlock(&s->lock);
    return c;
}

int sky_source_pose(sky_source *s, sky_pose *out) {
    pthread_mutex_lock(&s->lock);
    int has = s->has_pose && s->fd >= 0;
    if (has) *out = s->pose;
    pthread_mutex_unlock(&s->lock);
    return has;
}

static const char *stereo_name(sky_stereo v) {
    return v == SKY_STEREO_LEFT_RIGHT ? "left-right" : v == SKY_STEREO_TOP_BOTTOM ? "top-bottom" : "mono";
}

static const char *format_name(sky_format v) { return v == SKY_FORMAT_H264 ? "h264" : v == SKY_FORMAT_PNG ? "png" : "jpeg"; }

/* Sends the announcing text message and the binary message as one write. Caller holds the lock. */
static int send_pair(sky_source *s, const char *json, size_t json_len, const uint8_t *data, size_t size) {
    uint8_t h1[10], h2[10];
    struct iovec iov[4] = {{h1, (size_t)ws_header(h1, 1, json_len)},
                           {(void *)json, json_len},
                           {h2, (size_t)ws_header(h2, 2, size)},
                           {(void *)data, size}};
    if (send_all(s->fd, iov, 4)) {
        shutdown(s->fd, SHUT_RDWR); /* the reader thread notices and cleans up */
        return SKY_ERROR;
    }
    return SKY_OK;
}

int sky_source_send_frame(sky_source *s, const sky_frame *f) {
    char j[512], *p = j;
    p += sprintf(p, "{\"type\":\"frame\",\"projection\":\"rect\",\"stereo\":\"%s\",\"format\":\"%s\"", stereo_name(f->stereo),
                 format_name(f->format));
    if (f->format == SKY_FORMAT_H264) p += sprintf(p, ",\"key\":%s", f->key ? "true" : "false");
    p += sprintf(p, ",\"bytes\":%zu,\"q\":[", f->size);
    for (int i = 0; i < 4; i++) {
        if (i) *p++ = ',';
        p += put_num(p, f->q[i], 6);
    }
    p += sprintf(p, "],\"t\":%lld,\"fovH\":", (long long)f->t_ms);
    p += put_num(p, f->fov_h, 3);
    p += sprintf(p, ",\"fovV\":");
    p += put_num(p, f->fov_v, 3);
    *p++ = '}';

    pthread_mutex_lock(&s->lock);
    int r;
    if (s->fd < 0) r = SKY_NO_CLIENT;
    else {
        int queued = 0;
        ioctl(s->fd, SIOCOUTQ, &queued);
        int video = f->format == SKY_FORMAT_H264;
        if (queued > BACKLOG_LIMIT) {
            if (video) s->need_key = 1;
            r = SKY_NEED_KEY;
        } else if (video && s->need_key && !f->key) r = SKY_NEED_KEY;
        else {
            r = send_pair(s, j, (size_t)(p - j), f->data, f->size);
            if (r == SKY_OK && video && f->key) s->need_key = 0;
        }
    }
    pthread_mutex_unlock(&s->lock);
    return r;
}

int sky_source_send_pano(sky_source *s, const sky_pano *pn) {
    char j[512], id[128], *p = j;
    put_escaped(id, sizeof id, pn->id ? pn->id : "pano");
    p += sprintf(p, "{\"type\":\"pano\",\"id\":\"%s\",\"projection\":\"equirect\",\"stereo\":\"%s\",\"format\":\"%s\",\"bytes\":%zu,\"yaw\":",
                 id, stereo_name(pn->stereo), format_name(pn->format), pn->size);
    const char *yaw = pn->yaw ? pn->yaw : "view";
    if (!strcmp(yaw, "view") || !strcmp(yaw, "keep")) p += sprintf(p, "\"%s\"", yaw);
    else p += put_num(p, get_num(yaw), 3);
    p += sprintf(p, ",\"fovH\":");
    p += put_num(p, pn->fov_h > 0 ? pn->fov_h : 360, 3);
    p += sprintf(p, ",\"fovV\":");
    p += put_num(p, pn->fov_v > 0 ? pn->fov_v : 180, 3);
    *p++ = '}';

    pthread_mutex_lock(&s->lock);
    int r = s->fd < 0 ? SKY_NO_CLIENT : send_pair(s, j, (size_t)(p - j), pn->data, pn->size);
    pthread_mutex_unlock(&s->lock);
    return r;
}

int sky_source_address(sky_source *s, const char *host, char *out, size_t size) {
    char name[400];
    size_t n = 0;
    for (const unsigned char *c = (const unsigned char *)s->name; *c && n + 4 < sizeof name; c++) {
        if ((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z') || (*c >= '0' && *c <= '9') || *c == '-' || *c == '_' ||
            *c == '.')
            name[n++] = (char)*c;
        else n += (size_t)sprintf(name + n, "%%%02X", *c);
    }
    name[n] = 0;
    return snprintf(out, size, "ws://%s:%d/?code=%s&name=%s", host, s->port, s->code, name);
}

/* z-up world (east, north, up) -> y-up world (x right, y up, z back): turn by -90 degrees about x. */
void sky_quat_to_yup(const double q[4], float out[4]) {
    const double h = 0.70710678118654752;
    double w = q[0], x = q[1], y = q[2], z = q[3];
    /* (h, -h, 0, 0) * (w, x, y, z) */
    out[3] = (float)(h * w + h * x);
    out[0] = (float)(h * x - h * w);
    out[1] = (float)(h * y + h * z);
    out[2] = (float)(h * z - h * y);
}

void sky_quat_from_yup(const float q[4], double out[4]) {
    const double h = 0.70710678118654752;
    double x = q[0], y = q[1], z = q[2], w = q[3];
    /* (h, h, 0, 0) * (w, x, y, z) */
    out[0] = h * w - h * x;
    out[1] = h * x + h * w;
    out[2] = h * y - h * z;
    out[3] = h * z + h * y;
}

/*
 * sky_pipe: turns any H.264 Annex B stream on stdin into a Sky Glass viewport source.
 *
 *   ffmpeg -re -f lavfi -i testsrc2=size=1920x1080:rate=30 -c:v h264_nvenc -bf 0 -g 60 \
 *          -bsf:v h264_mp4toannexb -f h264 - | sky_pipe -port 8796 -code 1234 -fov 70 -fovv 42
 *
 * Each access unit is sent with the newest head pose the phone reported, so the picture stays where the
 * user was looking when it was made. Also the smallest example of using skysource.h.
 */
#include "../skysource/skysource.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static void on_client(void *user, const sky_display *d) {
    (void)user;
    if (d) fprintf(stderr, "sky_pipe: phone connected, display %dx%d fov %.1fx%.1f\n", d->width, d->height, d->fov_h, d->fov_v);
    else fprintf(stderr, "sky_pipe: phone left\n");
}

static void on_pointer(void *user, const sky_pointer *p) {
    (void)user;
    if (p->event == SKY_POINTER_CLICK) fprintf(stderr, "sky_pipe: click at yaw %.1f pitch %.1f\n", p->yaw, p->pitch);
}

/* Finds the next start code at or after `from`. Returns its offset and the code's length, or -1. */
static long next_start(const uint8_t *b, long from, long end, int *code_len) {
    for (long i = from; i + 3 <= end; i++) {
        if (b[i] == 0 && b[i + 1] == 0) {
            if (b[i + 2] == 1) {
                *code_len = 3;
                return i;
            }
            if (i + 4 <= end && b[i + 2] == 0 && b[i + 3] == 1) {
                *code_len = 4;
                return i;
            }
        }
    }
    return -1;
}

int main(int argc, char **argv) {
    sky_config cfg;
    memset(&cfg, 0, sizeof cfg);
    cfg.name = "Video pipe";
    cfg.code = "0000";
    cfg.port = 8796;
    cfg.kind = SKY_KIND_VIEWPORT;
    cfg.pose_hz = 30;
    cfg.callbacks.on_client = on_client;
    cfg.callbacks.on_pointer = on_pointer;
    double fov_h = 70, fov_v = 42;
    sky_stereo stereo = SKY_STEREO_MONO;
    for (int i = 1; i + 1 < argc; i += 2) {
        const char *k = argv[i], *v = argv[i + 1];
        if (!strcmp(k, "-port")) cfg.port = (uint16_t)atoi(v);
        else if (!strcmp(k, "-code")) cfg.code = v;
        else if (!strcmp(k, "-name")) cfg.name = v;
        else if (!strcmp(k, "-fov")) fov_h = atof(v);
        else if (!strcmp(k, "-fovv")) fov_v = atof(v);
        else if (!strcmp(k, "-stereo")) stereo = !strcmp(v, "left-right") ? SKY_STEREO_LEFT_RIGHT : !strcmp(v, "top-bottom") ? SKY_STEREO_TOP_BOTTOM : SKY_STEREO_MONO;
    }
    sky_source *src = sky_source_start(&cfg);
    if (!src) return 1;

    size_t cap = 8 << 20;
    uint8_t *buf = malloc(cap);
    long len = 0;        /* bytes in buf */
    long scan = 0;       /* where to look for the next start code */
    int have_picture = 0, key = 0;
    long sent = 0, dropped = 0;
    const double identity[4] = {0.70710678, 0.70710678, 0, 0}; /* looking north at the horizon */

    for (;;) {
        if ((size_t)len == cap) {
            cap *= 2;
            buf = realloc(buf, cap);
        }
        ssize_t n = read(0, buf + len, cap - (size_t)len);
        if (n <= 0) break;
        len += n;
        for (;;) {
            int cl;
            long at = next_start(buf, scan, len, &cl);
            if (at < 0) {
                scan = len > 3 ? len - 3 : 0;
                break;
            }
            if (at + cl + 2 > len) { /* need the NAL header and its first payload byte */
                scan = at;
                break;
            }
            int type = buf[at + cl] & 0x1f;
            int picture = type == 1 || type == 5;
            int first_slice = picture && (buf[at + cl + 1] & 0x80);
            int starts_unit = have_picture && (!picture || first_slice);
            if (starts_unit) {
                long end = at;
                sky_frame f;
                memset(&f, 0, sizeof f);
                f.data = buf;
                f.size = (size_t)end;
                f.format = SKY_FORMAT_H264;
                f.stereo = stereo;
                f.key = key;
                f.fov_h = fov_h;
                f.fov_v = fov_v;
                sky_pose pose;
                if (sky_source_pose(src, &pose)) {
                    memcpy(f.q, pose.q, sizeof f.q);
                    f.t_ms = pose.t_ms;
                } else memcpy(f.q, identity, sizeof f.q);
                int r = sky_source_send_frame(src, &f);
                if (r == SKY_OK) sent++;
                else if (r == SKY_NEED_KEY) dropped++;
                if ((sent + dropped) % 300 == 299) fprintf(stderr, "sky_pipe: %ld frames sent, %ld dropped\n", sent, dropped);
                memmove(buf, buf + end, (size_t)(len - end));
                len -= end;
                at = 0;
                have_picture = 0;
                key = 0;
            }
            if (picture) have_picture = 1;
            if (type == 5) key = 1;
            scan = at + cl;
        }
    }
    sky_source_stop(src);
    return 0;
}

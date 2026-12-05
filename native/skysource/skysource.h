/*
 * skysource: the source side of the Sky Glass remote source contract (version 1) as a C library.
 *
 * A source is anything that gives the glasses a picture: a game engine, a video pipeline, a SteamVR
 * bridge. This library does the network part (WebSocket server, pairing code, messages), so a source
 * only hands over pictures and reads head poses and pointer events.
 *
 * Contract: docs/SOURCE-CONTRACT.md. Dependencies: POSIX sockets and pthreads only.
 *
 * Threads: callbacks run on the library's connection thread and must return quickly. The sky_source_*
 * functions may be called from any thread.
 */
#ifndef SKYSOURCE_H
#define SKYSOURCE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define SKY_PROTOCOL 1

typedef struct sky_source sky_source;

typedef enum { SKY_KIND_PANO = 0, SKY_KIND_VIEWPORT = 1 } sky_kind;
typedef enum { SKY_STEREO_MONO = 0, SKY_STEREO_LEFT_RIGHT = 1, SKY_STEREO_TOP_BOTTOM = 2 } sky_stereo;
typedef enum { SKY_FORMAT_JPEG = 0, SKY_FORMAT_PNG = 1, SKY_FORMAT_H264 = 2 } sky_format;
typedef enum { SKY_POINTER_MOVE = 0, SKY_POINTER_DOWN = 1, SKY_POINTER_UP = 2, SKY_POINTER_CLICK = 3 } sky_pointer_event;

/* Return values of the send functions. */
#define SKY_OK 0
#define SKY_NO_CLIENT 1 /* nobody is connected; nothing was sent */
#define SKY_NEED_KEY 2  /* video frame dropped (new client or slow network): send a key frame next */
#define SKY_ERROR (-1)

/* What the phone said about itself in "hello". One eye's view. */
typedef struct {
    int width, height;
    double fov_h, fov_v; /* degrees */
    double refresh_hz;
    int stereo;     /* 1: the glasses show a separate picture per eye */
    int video_h264; /* 1: the phone can decode H.264 frames */
} sky_display;

/*
 * Head orientation. q = (w, x, y, z) turns camera axes (x right, y up, z backwards) into world axes
 * (x east, y north, z up). t_ms is the phone's clock; echo q and t_ms in the frame rendered for this pose.
 */
typedef struct {
    double q[4];
    int64_t t_ms;
    double yaw, pitch, roll; /* degrees, the same orientation */
} sky_pose;

typedef struct {
    sky_pointer_event event;
    double yaw, pitch; /* degrees, same frame as the pose */
    int down;
    int has_uv; /* 1: u, v are valid (pointer is inside the current panorama) */
    double u, v;
} sky_pointer;

/* The phone's on-screen controller (optional; sent when the user turns it on). */
typedef struct {
    double stick_x, stick_y; /* -1..1, right and up positive */
    int a, b, grip, menu, stick_click;
} sky_input;

typedef struct {
    void *user;
    /* A phone connected and passed the pairing code (display != NULL), or it left (display == NULL). */
    void (*on_client)(void *user, const sky_display *display);
    void (*on_pose)(void *user, const sky_pose *pose);
    void (*on_pointer)(void *user, const sky_pointer *pointer);
    /* The phone would like the picture to cover this horizontal angle (degrees). Optional to honour. */
    void (*on_prefer)(void *user, double fov_h);
    /* Library messages (connects, refusals, errors). NULL: stderr. */
    void (*on_log)(void *user, const char *message);
    /* Thumbstick and buttons of the phone's on-screen controller changed. The trigger arrives as pointer down/up. */
    void (*on_input)(void *user, const sky_input *input);
} sky_callbacks;

typedef struct {
    const char *name; /* title in the app's source list */
    const char *code; /* pairing code the phone must present */
    const char *bind; /* address to listen on; NULL = all interfaces */
    uint16_t port;
    sky_kind kind;
    int pose_hz; /* > 0: ask the phone for head poses (30 is a good value for viewport sources) */
    sky_callbacks callbacks;
} sky_config;

/* One viewport picture. For H.264: one access unit in Annex B form, no B-frames. */
typedef struct {
    const uint8_t *data;
    size_t size;
    sky_format format;
    sky_stereo stereo;
    int key;             /* H.264: carries the parameter sets and decodes without earlier frames */
    double q[4];         /* the pose this picture was rendered for */
    int64_t t_ms;        /* that pose's t_ms */
    double fov_h, fov_v; /* degrees the picture covers (one eye), rectilinear */
} sky_frame;

/* One panorama (equirectangular image file). */
typedef struct {
    const uint8_t *data;
    size_t size;
    sky_format format; /* jpeg or png */
    sky_stereo stereo;
    const char *id;
    /* Where the image centre goes: "view" (where the user looks), "keep", or a heading in degrees as text. */
    const char *yaw;
    double fov_h, fov_v; /* 360 x 180 = full sphere */
} sky_pano;

/* Starts listening. Returns NULL when the port cannot be opened (the reason goes to on_log). */
sky_source *sky_source_start(const sky_config *config);
void sky_source_stop(sky_source *source);

int sky_source_connected(sky_source *source);
/* The last pose received. Returns 1 and fills *out, or 0 when there is none yet. */
int sky_source_pose(sky_source *source, sky_pose *out);

int sky_source_send_frame(sky_source *source, const sky_frame *frame);
int sky_source_send_pano(sky_source *source, const sky_pano *pano);

/* The address to show the user or put in a QR code: ws://HOST:PORT/?code=..&name=.. Returns the length. */
int sky_source_address(sky_source *source, const char *host, char *out, size_t out_size);

/*
 * Axis helpers. Contract poses use a z-up world (east, north, up). Most engines and OpenXR use y-up
 * (x right, y up, z backwards). These convert the orientation quaternion between the two.
 */
void sky_quat_to_yup(const double q_wxyz[4], float out_xyzw[4]);
void sky_quat_from_yup(const float q_xyzw[4], double out_wxyz[4]);

#ifdef __cplusplus
}
#endif
#endif

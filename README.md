# Sky Glass

> A 3DoF head-tracked sky view and remote display for XREAL glasses on Android,
> plus an open WebSocket **source contract** and a dependency-free C library
> (`libskysource`) for streaming your own content into it.

[![build](https://github.com/alikh31/skyglass/actions/workflows/build.yml/badge.svg)](https://github.com/alikh31/skyglass/actions/workflows/build.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)

> [!IMPORTANT]
> This is an **independent, community-built** project. It is **not affiliated
> with, authorized, or endorsed by XREAL**. "XREAL" and "XREAL One Pro" are
> trademarks of their respective owner and are used here only to name the
> hardware this app works with. No XREAL code or firmware is included.
> Use at your own risk; see the [disclaimer](#disclaimer).

## What's in this repository

| Part | Path | Description |
|------|------|-------------|
| Android app | [`app/`](./app/) | Pure Java, no AndroidX, OpenGL ES 2.0, minSdk 30. Head-tracked sky view, pluggable remote sources, phone as pointer. |
| Source contract v1 | [`docs/SOURCE-CONTRACT.md`](./docs/SOURCE-CONTRACT.md) | WebSocket protocol on the local network: panorama, viewport (JPEG / PNG / H.264), pose, pointer. |
| libskysource | [`native/`](./native/) | Dependency-free C implementation of the source side of the contract (Linux: C compiler, POSIX sockets, pthreads), plus the `sky_pipe` example source. |
| SteamVR connector (experimental) | [`bridge/steamvr/`](./bridge/steamvr/) | Shows SteamVR games on the glasses: one SteamVR driver plus one Vulkan capture layer, no other program. **Experimental, Linux only, verified on one machine** (NVIDIA). See [its README](./bridge/steamvr/README.md). |
| Unity example | [`examples/unity/`](./examples/unity/) | C# scripts for a Unity-based source (scripts only; bring your own scenes). |
| Tools | [`tools/`](./tools/) | `source/probe_client.py` (contract test client), `source/test_source.py` (reference source), `test/` (JVM logic tests), `build_catalog.py` (star data). |

## SteamVR connector (experimental)

> [!WARNING]
> Linux only, verified on **one machine**: Ubuntu 24.04, X11, NVIDIA RTX 5090 (driver 580), SteamVR 2.19.6.
> The AMD/Intel (VAAPI) encoder path has never run. Install, status and the launch script are verified
> on that machine; `install.sh uninstall` as a script and any second machine are **untested**.

Download `skyglass-steamvr-<version>-linux-x86_64.tar.gz` from [Releases](../../releases) and follow
[`bridge/steamvr/README.md`](./bridge/steamvr/README.md). Limits: head rotation only (no position);
the phone is the right-hand controller (aim, trigger, and optionally an on-screen thumbstick and buttons, not yet tried in a game); needs a GPU with hardware H.264
encoding and a connected display; pairing is a short code over plain WebSocket on the local network;
a SteamVR update restores the stock compositor until SteamVR is next started through the launch option.

## Requirements

- XREAL One Pro glasses
- Android 11 (API 30) or newer
- For writing sources: a C compiler on Linux; phone and source on the same local network

### Tested hardware

Exactly one combination has been verified: **XREAL One Pro + Pixel 10 Pro XL**
running an Android 17-based custom OS. Stock Android is **untested**. A code
path for the XREAL Air family exists but has **never run on real hardware**.
Reports for other combinations are very welcome (see [CONTRIBUTING](./CONTRIBUTING.md)).

## Quick start

### Install the app

Download the APK from [Releases](../../releases), or build it yourself with
JDK 21 and Android SDK 35 (the Gradle 8.9 wrapper and AGP 8.5.2 are pinned):

```bash
./gradlew assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```

### Stream your own content

```bash
make -C native
# -> native/out/libskysource.so, native/out/libskysource.a, native/out/sky_pipe
```

`sky_pipe` reads an H.264 elementary stream on stdin and serves it as a viewport source:

```bash
ffmpeg -re -f lavfi -i testsrc2=size=640x360:rate=30 \
  -c:v libx264 -preset ultrafast -tune zerolatency -bf 0 -g 30 -f h264 - \
  | native/out/sky_pipe -port 8796 -code 1234 -fov 70 -fovv 42
```

Then add the source in the app (scan its QR code or enter its address and
pairing code). `tools/source/probe_client.py` checks that a source speaks the
contract correctly. To write a source in another language, see
[`docs/SOURCE-CONTRACT.md`](./docs/SOURCE-CONTRACT.md).

### Logic tests

Plain JVM programs, no Android needed:

```bash
javac -d /tmp/t app/src/main/java/io/github/github/skyglass/{Astro,Mahony,XrealProtocol}.java \
  tools/test/io/github/github/skyglass/LogicTest.java && java -cp /tmp/t io.github.github.skyglass.LogicTest
```

The other programs in `tools/test/io/github/github/skyglass/` run the same way.

## Acknowledgements and third-party material

See [NOTICE.md](./NOTICE.md) for ZXing, d3-celestial star data and the
community reverse-engineering projects this work builds on.

## Disclaimer

This software is provided "as is", without warranty of any kind. It drives a
head-mounted display; take breaks, and do not use it while walking, driving or
operating machinery. The authors are not responsible for any damage, injury or
malfunction resulting from its use. It is not an official XREAL product and is
not supported by XREAL.

## License

[MIT](./LICENSE)
